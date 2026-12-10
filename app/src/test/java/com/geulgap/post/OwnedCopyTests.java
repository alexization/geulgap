package com.geulgap.post;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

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

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class OwnedCopyTests {

	// PointTests는 1부터, PurchaseTests는 1조부터, BalanceExperimentTests는 2조부터, PurchaseOrderExperimentTests는 3조부터
	// CHARGE 내역의 source_id를 센다. (type, source_id) 유일 제약에 걸리지 않게 4조부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(4_000_000_000_000L);

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("T21 구매 뒤 글이 수정됨: 글 상세는 고친 내용을, 소장본은 산 내용을 준다")
	void keepsOwnedCopyAfterUpdate() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		String readerToken = tokenOf(readerWith(5_000));

		send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		send("PUT", "/posts/" + postId, """
			{"title":"제목 2","body":"본문 2","price":1000}""", creatorToken);

		assertThat(send("GET", "/posts/" + postId, null, readerToken).body())
			.contains("\"title\":\"제목 2\"", "\"body\":\"본문 2\"");
		HttpResponse<String> ownedCopy = send("GET", "/posts/" + postId + "/owned-copy", null, readerToken);
		assertThat(ownedCopy.statusCode()).isEqualTo(200);
		assertThat(ownedCopy.body())
			.isEqualTo("{\"postId\":%d,\"title\":\"제목 1\",\"body\":\"본문 1\"}".formatted(postId));
	}

	@Test
	@DisplayName("구매하면 판이 한 줄 생기고 열람 권한이 그 판을 가리킨다")
	void purchaseLeavesRevision() throws Exception {
		long postId = writePost(tokenOf(signUp()), "제목 1", "본문 1", 1_000);
		long readerId = readerWith(5_000);
		long otherReaderId = readerWith(5_000);

		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerId));

		assertThat(jdbc.queryForList("select revision, title, body from post_revision where post_id = ?", postId))
			.containsExactly(Map.of("revision", 1L, "title", "제목 1", "body", "본문 1"));
		assertThat(accessRevisionOf(readerId, postId)).isEqualTo(1);

		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(otherReaderId));

		assertThat(revisionCountOf(postId)).isEqualTo(1);
		assertThat(accessRevisionOf(otherReaderId, postId)).isEqualTo(1);
		HttpResponse<String> ownedCopy = send("GET", "/posts/" + postId + "/owned-copy", null, tokenOf(readerId));
		HttpResponse<String> otherOwnedCopy = send("GET", "/posts/" + postId + "/owned-copy", null, tokenOf(otherReaderId));
		assertThat(ownedCopy.statusCode()).isEqualTo(200);
		assertThat(otherOwnedCopy.body()).isEqualTo(ownedCopy.body());
	}

	@Test
	@DisplayName("내용 번호는 제목이나 본문이 바뀔 때만 오른다")
	void raisesRevisionOnlyWhenTitleOrBodyChanges() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);

		assertThat(revisionOf(postId)).isEqualTo(1);
		update(creatorToken, postId, "제목 1", "본문 1", 2_000);
		assertThat(revisionOf(postId)).isEqualTo(1);
		update(creatorToken, postId, "제목 2", "본문 1", 2_000);
		assertThat(revisionOf(postId)).isEqualTo(2);
		update(creatorToken, postId, "제목 2", "본문 2", 2_000);
		assertThat(revisionOf(postId)).isEqualTo(3);
		update(creatorToken, postId, "제목 2", "본문 2", 2_000);
		assertThat(revisionOf(postId)).isEqualTo(3);
	}

	@Test
	@DisplayName("가격만 고친 뒤 다른 독자가 사도 판이 늘지 않는다")
	void priceOnlyUpdateAddsNoRevision() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);

		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerWith(5_000)));
		update(creatorToken, postId, "제목 1", "본문 1", 2_000);
		long otherReaderId = readerWith(5_000);
		HttpResponse<String> other = send("POST", "/posts/" + postId + "/purchase", null, tokenOf(otherReaderId));

		assertThat(other.statusCode()).isEqualTo(200);
		assertThat(revisionCountOf(postId)).isEqualTo(1);
		assertThat(accessRevisionOf(otherReaderId, postId)).isEqualTo(1);
	}

	@Test
	@DisplayName("소장본을 볼 수 없는 경우: 토큰이 없으면 401, 구매하지 않은 회원과 창작자와 없는 글은 404다")
	void rejectsOwnedCopy() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerWith(5_000)));
		String path = "/posts/" + postId + "/owned-copy";

		assertThat(send("GET", path, null, null).statusCode()).isEqualTo(401);
		assertNotFound(send("GET", path, null, tokenOf(signUp())));
		assertNotFound(send("GET", path, null, creatorToken));
		assertNotFound(send("GET", "/posts/" + Long.MAX_VALUE + "/owned-copy", null, tokenOf(signUp())));
	}

	@Test
	@DisplayName("다시 온 구매 요청은 판과 열람 권한을 늘리지 않는다")
	void repeatedPurchaseAddsNothing() throws Exception {
		long postId = writePost(tokenOf(signUp()), "제목 1", "본문 1", 1_000);
		String readerToken = tokenOf(readerWith(5_000));

		send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		HttpResponse<String> again = send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		assertThat(again.statusCode()).isEqualTo(200);
		assertThat(revisionCountOf(postId)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from post_access where post_id = ?", Long.class, postId))
			.isEqualTo(1);
	}

	@Test
	@DisplayName("잔액 부족으로 거절된 구매는 판을 남기지 않는다")
	void rejectedPurchaseLeavesNoRevision() throws Exception {
		long postId = writePost(tokenOf(signUp()), "제목 1", "본문 1", 1_000);

		HttpResponse<String> response = send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerWith(500)));

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(revisionCountOf(postId)).isZero();
	}

	private static void assertNotFound(HttpResponse<String> response) {
		assertThat(response.statusCode()).isEqualTo(404);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	private void update(String creatorToken, long postId, String title, String body, long price) throws Exception {
		assertThat(send("PUT", "/posts/" + postId, """
			{"title":"%s","body":"%s","price":%d}""".formatted(title, body, price), creatorToken).statusCode())
			.isEqualTo(200);
	}

	private long revisionOf(long postId) {
		return jdbc.queryForObject("select revision from post where id = ?", Long.class, postId);
	}

	private long revisionCountOf(long postId) {
		return jdbc.queryForObject("select count(*) from post_revision where post_id = ?", Long.class, postId);
	}

	private long accessRevisionOf(long readerId, long postId) {
		return jdbc.queryForObject("select revision from post_access where reader_id = ? and post_id = ?",
				Long.class, readerId, postId);
	}

	private long readerWith(long balance) throws Exception {
		long readerId = signUp();
		addCharge(readerId, balance);
		return readerId;
	}

	private void addCharge(long memberId, long amount) {
		jdbc.update("update member_point set balance = balance + ? where member_id = ?", amount, memberId);
		jdbc.update("""
				insert into point_history (member_id, type, amount, balance_after, source_id, created_at)
				select ?, 'CHARGE', ?, balance, ?, now(6) from member_point where member_id = ?""",
				memberId, amount, sourceIds.incrementAndGet(), memberId);
	}

	// 다른 회원이 채널을 열고 쓴 글이다.
	private long writePost(String creatorToken, String title, String body, long price) throws Exception {
		send("POST", "/channels", """
			{"name":"내 채널"}""", creatorToken);
		return idOf(send("POST", "/posts", """
			{"title":"%s","body":"%s","price":%d}""".formatted(title, body, price), creatorToken).body());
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
