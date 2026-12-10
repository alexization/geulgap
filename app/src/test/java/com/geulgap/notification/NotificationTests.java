package com.geulgap.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class NotificationTests {

	// 다른 테스트 클래스도 같은 MySQL에 CHARGE 내역을 넣는다. (type, source_id) 유일 제약에 걸리지 않게 앞의 클래스들이 쓰지 않는 수부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(7_000_000_000_000L);

	static final String EMPTY_LIST = """
		{"notifications":[],"nextCursor":null}""";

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
	@DisplayName("T19 구매 성공(알림)")
	void notifiesSale() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		long postId = writePost(creatorToken, "첫 유료 글", 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);

		HttpResponse<String> purchase = purchase(postId, readerId);

		assertThat(purchase.statusCode()).isEqualTo(200);
		long purchaseId = idOf(purchase.body());
		String message = "'첫 유료 글' 글이 1000포인트에 구매됐습니다";
		List<Map<String, Object>> rows = jdbc.queryForList(
				"select id, purchase_id, message from notification where recipient_id = ?",
				creatorId);
		assertThat(rows).hasSize(1);
		assertThat(rows.getFirst()).containsEntry("purchase_id", purchaseId).containsEntry("message", message);
		assertThat(requestsTo(creatorId)).containsExactly("""
			{"recipientId":%d,"message":"%s"}""".formatted(creatorId, message));
		assertThat(notificationsOf(creatorToken)).matches(
				"\\{\"notifications\":\\[\\{\"id\":%d,\"message\":\"%s\",\"purchaseId\":%d,\"createdAt\":\"[^\"]+\"}],\"nextCursor\":null}"
					.formatted(rows.getFirst().get("id"), message, purchaseId));
		assertThat(send("GET", "/stats/sales", null, creatorToken).body())
			.startsWith("{\"count\":1,\"amount\":1000,");
		assertBalanceMatchesHistories(readerId);
	}

	// 지금 동작을 고정하는 테스트다. 구매 뒤 처리를 구매에서 떼어 내면 기대 결과가 "구매는 남는다"로 뒤집힌다.
	@Test
	@DisplayName("T18 모의 발송이 실패")
	void rollsBackPurchaseWhenSendFails() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		long postId = writePost(creatorToken, "유료 글", 1_000);
		long readerId = signUp();
		String readerToken = tokenOf(readerId);
		addCharge(readerId, 5_000);
		fakeSender.respondWith(500);

		HttpResponse<String> failed = purchase(postId, readerId);

		assertThat(failed.statusCode()).isEqualTo(502);
		assertThat(countOf("select count(*) from purchase where reader_id = ? and post_id = ?", readerId, postId))
			.as("purchase 줄").isZero();
		assertThat(countOf("select count(*) from post_access where reader_id = ? and post_id = ?", readerId, postId))
			.as("post_access 줄").isZero();
		assertThat(countOf("select count(*) from post_revision where post_id = ?", postId)).as("post_revision 줄")
			.isZero();
		assertThat(countOf("select count(*) from notification where recipient_id = ?", creatorId))
			.as("notification 줄").isZero();
		assertThat(balanceOf(readerId)).isEqualTo(5_000);
		assertThat(countOf("select count(*) from point_history where member_id = ? and type = 'PURCHASE'", readerId))
			.as("PURCHASE 포인트 내역").isZero();
		assertThat(send("GET", "/stats/sales", null, creatorToken).body()).isEqualTo("""
			{"count":0,"amount":0,"posts":[],"nextCursor":null}""");
		assertThat(send("GET", "/library", null, readerToken).body()).isEqualTo("{\"items\":[],\"nextCursor\":null}");
		assertThat(send("GET", "/posts/" + postId, null, readerToken).body()).contains("\"body\":null");
		assertBalanceMatchesHistories(readerId);

		fakeSender.reset();
		HttpResponse<String> retried = purchase(postId, readerId);

		assertThat(retried.statusCode()).isEqualTo(200);
		assertThat(balanceOf(readerId)).isEqualTo(4_000);
	}

	@Test
	@DisplayName("이미 구매한 글의 구매 요청은 알림을 만들지 않는다")
	void doesNotNotifyRepeatedPurchase() throws Exception {
		long creatorId = signUp();
		long postId = writePost(tokenOf(creatorId), "유료 글", 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);

		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);
		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);

		assertThat(countOf("select count(*) from notification where recipient_id = ?", creatorId)).isEqualTo(1);
		assertThat(requestsTo(creatorId)).hasSize(1);
	}

	@Test
	@DisplayName("잔액이 모자란 구매는 발송을 부르지 않는다")
	void doesNotSendForRejectedPurchase() throws Exception {
		long creatorId = signUp();
		long postId = writePost(tokenOf(creatorId), "유료 글", 1_000);
		long readerId = signUp();
		addCharge(readerId, 500);

		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(409);

		assertThat(countOf("select count(*) from notification where recipient_id = ?", creatorId)).isZero();
		assertThat(requestsTo(creatorId)).isEmpty();
	}

	@Test
	@DisplayName("알림의 문장은 구매 시점의 제목이다")
	void keepsTitleAtPurchase() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "옛 제목", 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		assertThat(purchase(postId, readerId).statusCode()).isEqualTo(200);

		assertThat(send("PUT", "/posts/" + postId, """
			{"title":"새 제목","body":"본문","price":1000}""", creatorToken).statusCode()).isEqualTo(200);

		assertThat(notificationsOf(creatorToken)).contains("\"message\":\"'옛 제목' 글이 1000포인트에 구매됐습니다\"")
			.doesNotContain("새 제목");
	}

	@Test
	@DisplayName("알림 목록은 최근 순서이고 자기 것만 있다")
	void showsOwnNotificationsLatestFirst() throws Exception {
		String creatorToken = tokenOf(signUp());
		long firstPostId = writePost(creatorToken, "첫 글", 1_000);
		long secondPostId = writePost(creatorToken, "둘째 글", 500);
		String otherCreatorToken = tokenOf(signUp());
		long otherPostId = writePost(otherCreatorToken, "남의 글", 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		assertThat(purchase(firstPostId, readerId).statusCode()).isEqualTo(200);
		assertThat(purchase(secondPostId, readerId).statusCode()).isEqualTo(200);
		assertThat(purchase(otherPostId, readerId).statusCode()).isEqualTo(200);

		assertThat(messagesOf(notificationsOf(creatorToken)))
			.containsExactly("'둘째 글' 글이 500포인트에 구매됐습니다", "'첫 글' 글이 1000포인트에 구매됐습니다");
		assertThat(messagesOf(notificationsOf(otherCreatorToken))).containsExactly("'남의 글' 글이 1000포인트에 구매됐습니다");
		assertThat(notificationsOf(tokenOf(readerId))).as("구매한 독자").isEqualTo(EMPTY_LIST);
		assertThat(notificationsOf(tokenOf(signUp()))).as("채널이 없는 회원").isEqualTo(EMPTY_LIST);
	}

	@Test
	@DisplayName("알림 목록을 넘긴다")
	void pagesNotifications() throws Exception {
		String creatorToken = tokenOf(signUp());
		long readerId = signUp();
		addCharge(readerId, 21_000);
		for (int i = 0; i < 21; i++) {
			assertThat(purchase(writePost(creatorToken, "유료 글", 1_000), readerId).statusCode()).isEqualTo(200);
		}

		String first = notificationsOf(creatorToken);
		List<Long> firstIds = idsOf(first);
		String second = notificationsOf(creatorToken, firstIds.getLast());
		List<Long> secondIds = idsOf(second);

		assertThat(firstIds).hasSize(20);
		assertThat(first).endsWith("\"nextCursor\":" + firstIds.getLast() + "}");
		assertThat(secondIds).hasSize(1);
		assertThat(second).endsWith("\"nextCursor\":null}");
		List<Long> all = new ArrayList<>(firstIds);
		all.addAll(secondIds);
		assertThat(all).doesNotHaveDuplicates().isSortedAccordingTo(Comparator.reverseOrder());
	}

	@Test
	@DisplayName("토큰 없는 요청은 401이고, 숫자가 아닌 cursor는 400이다")
	void rejectsBadRequests() throws Exception {
		assertThat(send("GET", "/notifications", null, null).statusCode()).isEqualTo(401);
		assertThat(send("GET", "/notifications?cursor=abc", null, tokenOf(signUp())).statusCode()).isEqualTo(400);
	}

	private String notificationsOf(String token, long cursor) throws Exception {
		HttpResponse<String> response = send("GET", "/notifications?cursor=" + cursor, null, token);
		assertThat(response.statusCode()).isEqualTo(200);
		return response.body();
	}

	private static List<Long> idsOf(String body) {
		List<Long> ids = new ArrayList<>();
		Matcher matcher = Pattern.compile("\\{\"id\":(\\d+),").matcher(body);
		while (matcher.find()) {
			ids.add(Long.parseLong(matcher.group(1)));
		}
		return ids;
	}

	private static List<String> messagesOf(String body) {
		List<String> messages = new ArrayList<>();
		Matcher matcher = Pattern.compile("\"message\":\"([^\"]+)\"").matcher(body);
		while (matcher.find()) {
			messages.add(matcher.group(1));
		}
		return messages;
	}

	private long countOf(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	private String notificationsOf(String token) throws Exception {
		HttpResponse<String> response = send("GET", "/notifications", null, token);
		assertThat(response.statusCode()).isEqualTo(200);
		return response.body();
	}

	// 받은 요청은 모든 테스트가 같이 쌓는다. 이 창작자에게 가는 것만 고른다.
	private List<String> requestsTo(long recipientId) {
		return fakeSender.requests().stream().filter(body -> body.startsWith("{\"recipientId\":" + recipientId + ","))
			.toList();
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
	private long writePost(String creatorToken, String title, long price) throws Exception {
		send("POST", "/channels", """
			{"name":"내 채널"}""", creatorToken);
		return idOf(send("POST", "/posts", """
			{"title":"%s","body":"본문","price":%d}""".formatted(title, price), creatorToken).body());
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
