package com.geulgap.point;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.geulgap.TestcontainersConfiguration;
import com.geulgap.auth.AccessTokenIssuer;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

// 가짜 PG 없이 돈다. 충전이 남기는 줄(잔액, 포인트 내역)을 JDBC로 직접 넣는다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class PointTests {

	static final AtomicLong sourceIds = new AtomicLong();

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Autowired
	MemberPointRepository memberPoints;

	@Autowired
	TransactionTemplate tx;

	@Autowired
	EntityManager em;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("가입 직후 잔액은 0이고, 충전 뒤에는 충전한 금액이다")
	void returnsBalance() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);

		HttpResponse<String> before = send("/points", token);
		addCharge(memberId, 10_000);
		HttpResponse<String> after = send("/points", token);

		assertThat(before.statusCode()).isEqualTo(200);
		assertThat(before.body()).isEqualTo("""
			{"balance":0}""");
		assertThat(after.body()).isEqualTo("""
			{"balance":10000}""");
	}

	@Test
	@DisplayName("포인트 내역 한 줄에 id, type, amount, balanceAfter, createdAt이 있다")
	void listsHistoryFields() throws Exception {
		long memberId = signUp();
		long historyId = addCharge(memberId, 10_000);

		HttpResponse<String> response = send("/points/histories", tokenOf(memberId));

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).matches(
				"\\{\"histories\":\\[\\{\"id\":%d,\"type\":\"CHARGE\",\"amount\":10000,\"balanceAfter\":10000,\"createdAt\":\"[^\"]+\"}],\"nextCursor\":null}"
					.formatted(historyId));
	}

	@Test
	@DisplayName("포인트 내역 21줄이면 첫 페이지가 최신 20개와 nextCursor, 둘째 페이지가 1개와 null이다. 남의 내역은 섞이지 않는다")
	void pagesHistories() throws Exception {
		long memberId = signUp();
		long otherId = signUp();
		List<Long> written = new ArrayList<>();
		for (int i = 0; i < 21; i++) {
			written.add(addCharge(memberId, 1_000));
			addCharge(otherId, 1_000);
		}
		String token = tokenOf(memberId);

		String first = send("/points/histories", token).body();
		String second = send("/points/histories?cursor=" + nextCursorOf(first), token).body();

		assertThat(historyIdsOf(first)).isEqualTo(written.reversed().subList(0, 20));
		assertThat(nextCursorOf(first)).isEqualTo(written.get(1).toString());
		assertThat(historyIdsOf(second)).containsExactly(written.getFirst());
		assertThat(nextCursorOf(second)).isNull();
	}

	@Test
	@DisplayName("포인트 내역이 없으면 빈 목록과 null이다")
	void listsNoHistories() throws Exception {
		HttpResponse<String> response = send("/points/histories", tokenOf(signUp()));

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo("""
			{"histories":[],"nextCursor":null}""");
	}

	// 구매가 포인트 줄을 락으로 처음 읽어야 하는 근거다. refresh 뒤에는 최신 잔액을 받을 것으로 봤는데 옛 잔액이 나왔다.
	// SQL 로그를 보면 findForUpdate만 FOR UPDATE를 보내고, refresh 둘은 FOR UPDATE 없는 SELECT를 보낸다(락을 건 refresh는 이미 잡은 락이라 그런 것으로 보인다).
	// FOR UPDATE 없는 SELECT는 REPEATABLE READ에서 처음 findById가 찍은 스냅샷을 읽는다.
	@Test
	@DisplayName("락 없이 읽어 둔 포인트 줄을 같은 트랜잭션에서 잠그고 다시 읽으면 옛 잔액을 받는다. refresh를 해도, 락을 걸고 refresh를 해도 옛 잔액이다")
	void lockedReadReturnsEntityAlreadyRead() throws Exception {
		long memberId = signUp();
		addCharge(memberId, 10_000);

		tx.executeWithoutResult(status -> {
			MemberPoint read = memberPoints.findById(memberId).orElseThrow();
			// 다른 스레드라 다른 트랜잭션이다. findById가 락 없이 읽었으므로 기다리지 않고 커밋한다.
			try (var executor = Executors.newSingleThreadExecutor()) {
				executor.submit(() -> jdbc.update("update member_point set balance = 7000 where member_id = ?", memberId))
					.get();
			}
			catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
			MemberPoint locked = memberPoints.findForUpdate(memberId).orElseThrow();
			long lockedBalance = locked.getBalance();
			em.refresh(locked);
			long refreshedBalance = locked.getBalance();
			em.refresh(locked, LockModeType.PESSIMISTIC_WRITE);

			SoftAssertions.assertSoftly(softly -> {
				softly.assertThat(locked).as("findForUpdate가 돌려준 객체가 findById의 객체와 같다").isSameAs(read);
				softly.assertThat(lockedBalance).as("findForUpdate 뒤의 잔액").isEqualTo(10_000);
				softly.assertThat(refreshedBalance).as("refresh 뒤의 잔액").isEqualTo(10_000);
				softly.assertThat(locked.getBalance()).as("락을 건 refresh 뒤의 잔액").isEqualTo(10_000);
			});
		});

		assertThat(jdbc.queryForObject("select balance from member_point where member_id = ?", Long.class, memberId))
			.as("다른 트랜잭션이 커밋한 잔액").isEqualTo(7_000);
	}

	@Test
	@DisplayName("토큰이 없으면 잔액도 포인트 내역도 401이다")
	void rejectsWithoutToken() throws Exception {
		assertThat(send("/points", null).statusCode()).isEqualTo(401);
		assertThat(send("/points/histories", null).statusCode()).isEqualTo(401);
	}

	// 충전 하나가 남기는 줄과 같다: 잔액을 늘리고 포인트 내역 한 줄. source_id는 (type, source_id) 유일 제약만 피하면 된다.
	// 같은 MySQL에 PurchaseTests도 CHARGE 내역을 넣지만 source_id를 아주 큰 수부터 세서 겹치지 않는다(가짜 PG를 쓰는 ChargeTests는 컨텍스트와 MySQL이 따로다).
	private long addCharge(long memberId, long amount) {
		jdbc.update("update member_point set balance = balance + ? where member_id = ?", amount, memberId);
		jdbc.update("""
				insert into point_history (member_id, type, amount, balance_after, source_id, created_at)
				select ?, 'CHARGE', ?, balance, ?, now(6) from member_point where member_id = ?""",
				memberId, amount, sourceIds.incrementAndGet(), memberId);
		return jdbc.queryForObject("select max(id) from point_history where member_id = ?", Long.class, memberId);
	}

	private static List<Long> historyIdsOf(String body) {
		return Pattern.compile("\"id\":(\\d+),").matcher(body).results().map(m -> Long.parseLong(m.group(1))).toList();
	}

	private static String nextCursorOf(String body) {
		Matcher matcher = Pattern.compile("\"nextCursor\":(\\d+|null)}$").matcher(body);
		assertThat(matcher.find()).as("목록 응답이 아님: %s", body).isTrue();
		return matcher.group(1).equals("null") ? null : matcher.group(1);
	}

	private String tokenOf(long memberId) {
		return accessTokenIssuer.issue(memberId, Instant.now());
	}

	private long signUp() throws Exception {
		String email = UUID.randomUUID() + "@example.com";
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/members"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString("""
				{"email":"%s","password":"password1","nickname":"독자"}""".formatted(email)))
			.build();
		HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
		return jdbc.queryForObject("select id from member where email = ?", Long.class, email);
	}

	private HttpResponse<String> send(String path, String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

}
