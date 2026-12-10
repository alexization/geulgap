package com.geulgap.stats;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.assertj.core.api.SoftAssertions;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.geulgap.TestcontainersConfiguration;
import com.geulgap.auth.AccessTokenIssuer;

import jakarta.persistence.EntityManagerFactory;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class SalesStatTests {

	// 다른 테스트 클래스도 같은 MySQL에 CHARGE 내역을 넣는다. (type, source_id) 유일 제약에 걸리지 않게 앞의 클래스들이 쓰지 않는 수부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(6_000_000_000_000L);

	static final String EMPTY_STATS = """
		{"count":0,"amount":0,"posts":[],"nextCursor":null}""";

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Autowired
	EntityManagerFactory entityManagerFactory;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("T19 구매 성공(통계)")
	void recordsSalesStat() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);

		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);

		assertThat(statsOf(creatorToken)).isEqualTo("""
			{"count":1,"amount":1000,"posts":[{"postId":%d,"title":"유료 글","count":1,"amount":1000}],"nextCursor":null}"""
			.formatted(postId));

		long otherReaderId = signUp();
		addCharge(otherReaderId, 5_000);
		assertThat(purchase(postId, otherReaderId).statusCode()).isEqualTo(200);

		assertThat(statsOf(creatorToken)).isEqualTo("""
			{"count":2,"amount":2000,"posts":[{"postId":%d,"title":"유료 글","count":2,"amount":2000}],"nextCursor":null}"""
			.formatted(postId));

		long cheapPostId = writePost(creatorToken, 500);
		assertThat(purchase(cheapPostId, otherReaderId).statusCode()).isEqualTo(200);

		assertThat(statsOf(creatorToken)).isEqualTo("""
			{"count":3,"amount":2500,"posts":[{"postId":%d,"title":"유료 글","count":1,"amount":500},\
			{"postId":%d,"title":"유료 글","count":2,"amount":2000}],"nextCursor":null}"""
			.formatted(cheapPostId, postId));
		assertBalanceMatchesHistories(readerId);
		assertBalanceMatchesHistories(otherReaderId);
	}

	@Test
	@DisplayName("T20 여러 독자가 한 창작자의 글들을 동시에 구매")
	void recordsSalesStatConcurrently() throws Exception {
		long creatorId = signUp();
		List<Long> postIds = writePosts(tokenOf(creatorId), 5, 1_000);
		List<Long> readerIds = new ArrayList<>();
		List<Long> targets = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			long readerId = signUp();
			addCharge(readerId, 5_000);
			readerIds.add(readerId);
			targets.add(postIds.get(i % 5));
		}
		assertThat(jdbc.queryForObject("select count(*) from creator_sales_stat where creator_id = ?", Long.class,
				creatorId)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from post_sales_stat where creator_id = ?", Long.class,
				creatorId)).isZero();

		List<Integer> statuses = purchaseAtOnce(readerIds, targets).stream().map(HttpResponse::statusCode).toList();

		// 통계 줄이 없어도 예외 없이 모든 단언의 결과를 보이려고 목록으로 읽는다.
		Map<String, Object> creatorStat = jdbc.queryForList(
				"select purchase_count, amount from creator_sales_stat where creator_id = ?", creatorId)
			.stream().findFirst().orElse(Map.of());
		long purchaseRows = jdbc.queryForObject("select count(*) from purchase where creator_id = ?", Long.class,
				creatorId);
		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(statuses).as("응답 상태").hasSize(10).containsOnly(200);
			softly.assertThat(creatorStat.get("purchase_count")).as("창작자 통계의 건수").isEqualTo(10L);
			softly.assertThat(purchaseRows).as("그 창작자의 purchase 줄 수").isEqualTo(10L);
			softly.assertThat(creatorStat.get("amount")).as("창작자 통계의 금액").isEqualTo(10_000L);
			for (long postId : postIds) {
				softly.assertThat(jdbc.queryForList("select purchase_count, amount from post_sales_stat where post_id = ?",
						postId)).as("글 %d의 통계", postId).containsExactly(Map.of("purchase_count", 2L, "amount", 2_000L));
			}
			for (long readerId : readerIds) {
				softly.assertThat(balanceOf(readerId)).as("잔액 = 포인트 내역 금액의 합").isEqualTo(historySumOf(readerId));
				softly.assertThat(balanceOf(readerId)).as("잔액 ≥ 0").isNotNegative();
			}
		});
	}

	@Test
	@DisplayName("이미 구매한 글의 구매 요청은 통계를 올리지 않는다")
	void doesNotRecordRepeatedPurchase() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);

		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);
		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);

		assertThat(statsOf(creatorToken)).isEqualTo("""
			{"count":1,"amount":1000,"posts":[{"postId":%d,"title":"유료 글","count":1,"amount":1000}],"nextCursor":null}"""
			.formatted(postId));
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("거절된 구매는 통계를 올리지 않는다")
	void doesNotRecordRejectedPurchase() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		long paidId = writePost(creatorToken, 1_000);
		long freeId = writePost(creatorToken, 0);
		addCharge(creatorId, 5_000);
		long readerId = signUp();
		addCharge(readerId, 500);

		assertThat(purchase(paidId, readerId).statusCode()).as("잔액이 모자란 구매").isEqualTo(409);
		assertThat(purchase(paidId, creatorId).statusCode()).as("자기 글 구매").isEqualTo(403);
		assertThat(purchase(freeId, readerId).statusCode()).as("무료 글 구매").isEqualTo(409);

		assertThat(statsOf(creatorToken)).isEqualTo(EMPTY_STATS);
		assertBalanceMatchesHistories(readerId);
		assertBalanceMatchesHistories(creatorId);
	}

	@Test
	@DisplayName("통계의 금액은 구매 시점의 가격을 더한 것이다")
	void addsPriceAtPurchase() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		long otherReaderId = signUp();
		addCharge(otherReaderId, 5_000);

		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);
		assertThat(send("PUT", "/posts/" + postId, """
			{"title":"유료 글","body":"본문","price":2000}""", creatorToken).statusCode()).isEqualTo(200);
		assertThat(purchase(postId, otherReaderId).statusCode()).isEqualTo(200);

		assertThat(statsOf(creatorToken)).isEqualTo("""
			{"count":2,"amount":3000,"posts":[{"postId":%d,"title":"유료 글","count":2,"amount":3000}],"nextCursor":null}"""
			.formatted(postId));
	}

	@Test
	@DisplayName("삭제된 글의 통계도 남는다")
	void keepsStatOfDeletedPost() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);

		assertThat(send("DELETE", "/posts/" + postId, null, creatorToken).statusCode()).isEqualTo(204);

		assertThat(statsOf(creatorToken)).isEqualTo("""
			{"count":1,"amount":1000,"posts":[{"postId":%d,"title":"유료 글","count":1,"amount":1000}],"nextCursor":null}"""
			.formatted(postId));
	}

	@Test
	@DisplayName("통계에는 자기 글만 있다")
	void showsOwnStatOnly() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		String otherCreatorToken = tokenOf(signUp());
		long otherPostId = writePost(otherCreatorToken, 500);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);
		assertThat(purchase(otherPostId, readerId).statusCode()).isEqualTo(200);
		String unsoldCreatorToken = tokenOf(signUp());
		writePost(unsoldCreatorToken, 1_000);

		assertThat(statsOf(creatorToken)).isEqualTo("""
			{"count":1,"amount":1000,"posts":[{"postId":%d,"title":"유료 글","count":1,"amount":1000}],"nextCursor":null}"""
			.formatted(postId));
		assertThat(statsOf(otherCreatorToken)).isEqualTo("""
			{"count":1,"amount":500,"posts":[{"postId":%d,"title":"유료 글","count":1,"amount":500}],"nextCursor":null}"""
			.formatted(otherPostId));
		assertThat(statsOf(unsoldCreatorToken)).as("한 번도 팔지 않은 회원").isEqualTo(EMPTY_STATS);
		assertThat(statsOf(tokenOf(readerId))).as("채널이 없는 회원").isEqualTo(EMPTY_STATS);
	}

	@Test
	@DisplayName("글별 통계 목록을 넘긴다")
	void pagesPostStats() throws Exception {
		String creatorToken = tokenOf(signUp());
		List<Long> postIds = writePosts(creatorToken, 21, 1_000);
		long readerId = signUp();
		addCharge(readerId, 21_000);
		for (long postId : postIds) {
			assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);
		}

		String first = statsOf(creatorToken);
		List<Long> firstIds = postIdsOf(first);
		String second = send("GET", "/stats/sales?cursor=" + firstIds.getLast(), null, creatorToken).body();

		assertThat(firstIds).isEqualTo(postIds.reversed().subList(0, 20));
		assertThat(first).startsWith("{\"count\":21,\"amount\":21000,")
			.endsWith("\"nextCursor\":" + firstIds.getLast() + "}");
		assertThat(postIdsOf(second)).containsExactly(postIds.getFirst());
		assertThat(second).startsWith("{\"count\":21,\"amount\":21000,").endsWith("\"nextCursor\":null}");
	}

	@Test
	@DisplayName("토큰 없는 요청은 401이고, 숫자가 아닌 cursor는 400이다")
	void rejectsBadRequests() throws Exception {
		assertThat(send("GET", "/stats/sales", null, null).statusCode()).isEqualTo(401);
		assertThat(send("GET", "/stats/sales?cursor=abc", null, tokenOf(signUp())).statusCode()).isEqualTo(400);
	}

	@Test
	@DisplayName("글별 통계가 있는 창작자의 통계 조회는 쿼리가 3번이고, 한 번도 팔지 않은 회원은 2번이다")
	void countsQueries() throws Exception {
		String creatorToken = tokenOf(signUp());
		List<Long> postIds = writePosts(creatorToken, 3, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		for (long postId : postIds) {
			assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);
		}
		String unsoldToken = tokenOf(signUp());

		Statistics statistics = clearedStatistics();
		String body = statsOf(creatorToken);
		long queries = statistics.getPrepareStatementCount();
		statistics.clear();
		statsOf(unsoldToken);
		long unsoldQueries = statistics.getPrepareStatementCount();

		assertThat(postIdsOf(body)).isEqualTo(postIds.reversed());
		assertThat(queries).isEqualTo(3);
		assertThat(unsoldQueries).isEqualTo(2);
	}

	// 스레드가 래치에서 기다렸다가 한꺼번에 구매 요청을 보낸다. i번째 독자가 i번째 글을 산다. 응답을 그 순서대로 돌려준다.
	private List<HttpResponse<String>> purchaseAtOnce(List<Long> readerIds, List<Long> postIds) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService executor = Executors.newFixedThreadPool(readerIds.size())) {
			List<Future<HttpResponse<String>>> futures = new ArrayList<>();
			for (int i = 0; i < readerIds.size(); i++) {
				String token = tokenOf(readerIds.get(i));
				long postId = postIds.get(i);
				futures.add(executor.submit(() -> {
					start.await();
					return send("POST", "/posts/" + postId + "/purchase", null, token);
				}));
			}
			start.countDown();
			List<HttpResponse<String>> responses = new ArrayList<>();
			for (Future<HttpResponse<String>> future : futures) {
				responses.add(future.get());
			}
			return responses;
		}
	}

	// 통계는 SessionFactory 전체의 누적값이다. 테스트가 차례로 돌아서 비운 뒤의 요청 하나만 잡힌다.
	private Statistics clearedStatistics() {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		statistics.clear();
		return statistics;
	}

	private static List<Long> postIdsOf(String body) {
		List<Long> ids = new ArrayList<>();
		Matcher matcher = Pattern.compile("\"postId\":(\\d+)").matcher(body);
		while (matcher.find()) {
			ids.add(Long.parseLong(matcher.group(1)));
		}
		return ids;
	}

	private String statsOf(String token) throws Exception {
		HttpResponse<String> response = send("GET", "/stats/sales", null, token);
		assertThat(response.statusCode()).isEqualTo(200);
		return response.body();
	}

	private HttpResponse<String> purchase(long postId, long readerId) throws Exception {
		return send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerId));
	}

	// 검증식: 잔액은 포인트 내역 금액의 합이고, 음수가 아니다.
	private void assertBalanceMatchesHistories(long memberId) {
		assertThat(balanceOf(memberId)).as("잔액 = 포인트 내역 금액의 합").isEqualTo(historySumOf(memberId));
		assertThat(balanceOf(memberId)).as("잔액 ≥ 0").isNotNegative();
	}

	private long historySumOf(long memberId) {
		return jdbc.queryForObject("select coalesce(sum(amount), 0) from point_history where member_id = ?",
				Long.class, memberId);
	}

	// 충전 하나가 남기는 줄과 같다: 잔액을 늘리고 CHARGE 포인트 내역 한 줄.
	private void addCharge(long memberId, long amount) {
		jdbc.update("update member_point set balance = balance + ? where member_id = ?", amount, memberId);
		jdbc.update("""
				insert into point_history (member_id, type, amount, balance_after, source_id, created_at)
				select ?, 'CHARGE', ?, balance, ?, now(6) from member_point where member_id = ?""",
				memberId, amount, sourceIds.incrementAndGet(), memberId);
	}

	private long balanceOf(long memberId) {
		return jdbc.queryForObject("select balance from member_point where member_id = ?", Long.class, memberId);
	}

	// 채널이 없으면 열고 글을 쓴다. 채널이 이미 있으면 채널을 여는 요청은 409로 끝나고 글은 그 채널에 들어간다.
	private long writePost(String creatorToken, long price) throws Exception {
		return writePosts(creatorToken, 1, price).getFirst();
	}

	private List<Long> writePosts(String creatorToken, int count, long price) throws Exception {
		send("POST", "/channels", """
			{"name":"내 채널"}""", creatorToken);
		List<Long> postIds = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			postIds.add(idOf(send("POST", "/posts", """
				{"title":"유료 글","body":"본문","price":%d}""".formatted(price), creatorToken).body()));
		}
		return postIds;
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
