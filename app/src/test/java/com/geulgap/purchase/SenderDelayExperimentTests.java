package com.geulgap.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.geulgap.FakeSender;
import com.geulgap.TestcontainersConfiguration;
import com.geulgap.auth.AccessTokenIssuer;

// 구매와 같은 트랜잭션에서 발송을 부를 때, 발송의 지연이 구매 응답 시간에 얼마나 더해지는지 잰다.
// 가짜 발송 서버의 지연을 0ms와 500ms로 두고, 구매 요청을 실제 HTTP로 한 건씩 차례로 보내 건마다 응답 시간을 잰다.
// 요청이 겹칠 때 뒤의 요청이 포인트 줄 락이나 커넥션을 기다리는 시간은 재지 않는다.
// 시간은 출력만 하고, 단언은 맞아야 하는 것에만 건다.
// PurchaseTests와 같은 어노테이션만 붙여 같은 컨텍스트, 같은 MySQL, 같은 커넥션 풀(기본값 10)을 쓴다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class SenderDelayExperimentTests {

	static final long PRICE = 100;

	static final int WARM_UP = 5;

	static final int RUNS = 20;

	// PointTests는 1부터, PurchaseTests는 1조, BalanceExperimentTests는 2조, PurchaseOrderExperimentTests는 3조, OwnedCopyTests는 4조,
	// LibraryTests는 5조, SalesStatTests는 6조, NotificationTests는 7조부터 CHARGE 내역의 source_id를 센다. 유일 제약에 걸리지 않게 8조부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(8_000_000_000_000L);

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Autowired
	FakeSender fakeSender;

	@Value("${local.server.port}")
	int port;

	@AfterEach
	void resetSender() {
		fakeSender.reset();
	}

	@Test
	@DisplayName("발송 지연 실험: 모의 발송의 지연이 0ms일 때와 500ms일 때 구매 응답 시간을 20번씩 잰다")
	void measuresPurchaseTimeBySenderDelay() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		List<Long> postIds = new ArrayList<>();
		for (int i = 0; i < WARM_UP + RUNS * 2; i++) {
			postIds.add(writePost(creatorToken, "글 " + i));
		}
		long readerId = signUp();
		String readerToken = tokenOf(readerId);
		addCharge(readerId, PRICE * postIds.size());

		measure(postIds.subList(0, WARM_UP), readerToken);
		long[] noDelay = measure(postIds.subList(WARM_UP, WARM_UP + RUNS), readerToken);
		fakeSender.delay(500);
		long[] delay500 = measure(postIds.subList(WARM_UP + RUNS, WARM_UP + RUNS * 2), readerToken);

		System.out.println(table("지연 0ms", noDelay) + table("지연 500ms", delay500));
		assertThat(Arrays.stream(delay500).min().orElseThrow()).isGreaterThanOrEqualTo(500);
	}

	// 건마다 요청을 보내기 직전부터 응답을 다 받은 직후까지를 ms로 돌려준다. 모든 응답이 200이어야 한다.
	// 클라이언트와 요청은 재기 전에 만든다. 클라이언트 하나를 같이 써서 연결을 다시 쓴다.
	private long[] measure(List<Long> postIds, String readerToken) throws Exception {
		HttpClient client = HttpClient.newHttpClient();
		long[] millis = new long[postIds.size()];
		for (int i = 0; i < millis.length; i++) {
			HttpRequest request = HttpRequest
				.newBuilder(URI.create("http://localhost:" + port + "/posts/" + postIds.get(i) + "/purchase"))
				.POST(HttpRequest.BodyPublishers.noBody())
				.header("Authorization", "Bearer " + readerToken)
				.build();
			long begin = System.nanoTime();
			HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
			millis[i] = (System.nanoTime() - begin) / 1_000_000;
			assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		}
		return millis;
	}

	private static String table(String name, long[] millis) {
		long[] sorted = millis.clone();
		Arrays.sort(sorted);
		// 건수가 짝수(20)라 가운데 두 값의 평균이다.
		double median = (sorted[sorted.length / 2 - 1] + sorted[sorted.length / 2]) / 2.0;
		return "%n[%s] %d건(ms, 보낸 순서): %s%n  중앙값 %.1f | 최소 %d | 최대 %d%n".formatted(name,
				millis.length, Arrays.toString(millis), median, sorted[0], sorted[sorted.length - 1]);
	}

	// 충전 하나가 남기는 줄과 같다: 잔액을 늘리고 CHARGE 포인트 내역 한 줄.
	private void addCharge(long memberId, long amount) {
		jdbc.update("update member_point set balance = balance + ? where member_id = ?", amount, memberId);
		jdbc.update("""
				insert into point_history (member_id, type, amount, balance_after, source_id, created_at)
				select ?, 'CHARGE', ?, balance, ?, now(6) from member_point where member_id = ?""",
				memberId, amount, sourceIds.incrementAndGet(), memberId);
	}

	// 채널이 없으면 열고 글을 쓴다. 채널이 이미 있으면 채널을 여는 요청은 409로 끝나고 글은 그 채널에 들어간다.
	private long writePost(String creatorToken, String title) throws Exception {
		send("POST", "/channels", """
			{"name":"내 채널"}""", creatorToken);
		return idOf(send("POST", "/posts", """
			{"title":"%s","body":"본문","price":%d}""".formatted(title, PRICE), creatorToken).body());
	}

	private String tokenOf(long memberId) {
		return accessTokenIssuer.issue(memberId, Instant.now());
	}

	private static long idOf(String body) {
		return Long.parseLong(body.replaceFirst("^\\{\"id\":(\\d+),.*$", "$1"));
	}

	private long signUp() throws Exception {
		String email = UUID.randomUUID() + "@example.com";
		send("POST", "/members", """
			{"email":"%s","password":"password1","nickname":"회원"}""".formatted(email), null);
		return jdbc.queryForObject("select id from member where email = ?", Long.class, email);
	}

	private HttpResponse<String> send(String method, String path, String body, String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		if (body != null) {
			request.header("Content-Type", "application/json");
		}
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

}
