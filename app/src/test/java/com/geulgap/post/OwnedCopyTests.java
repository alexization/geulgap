package com.geulgap.post;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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

	@Autowired
	TestClock clock;

	@Value("${local.server.port}")
	int port;

	@AfterEach
	void resetClock() {
		clock.reset();
	}

	// 기간이 지났는지는 서버 스레드가 Clock 빈에서 시각을 받아 판단한다. 그 빈을 시각을 정해 줄 수 있는 것으로 바꿔 끼운다.
	@TestConfiguration
	static class TestClockConfiguration {

		@Bean
		@Primary
		TestClock testClock() {
			return new TestClock();
		}

	}

	// 테스트가 정해 준 시각을, 정해 주지 않으면 실제 시각을 준다. 서버 스레드가 읽어서 volatile이다.
	static class TestClock extends Clock {

		private volatile Instant fixed;

		void set(Instant instant) {
			fixed = instant;
		}

		void reset() {
			fixed = null;
		}

		@Override
		public Instant instant() {
			Instant instant = fixed;
			return instant == null ? Instant.now() : instant;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			throw new UnsupportedOperationException();
		}

	}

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
		assertThat(ownedCopy.body()).isEqualTo(copyBody(postId, 1));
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
		assertRejects("owned-copy");
	}

	@Test
	@DisplayName("구매본을 볼 수 없는 경우: 토큰이 없으면 401, 구매하지 않은 회원과 창작자와 없는 글은 404다")
	void rejectsPurchasedCopy() throws Exception {
		assertRejects("purchased-copy");
	}

	private void assertRejects(String copy) throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerWith(5_000)));
		String path = "/posts/" + postId + "/" + copy;

		assertThat(send("GET", path, null, null).statusCode()).isEqualTo(401);
		assertNotFound(send("GET", path, null, tokenOf(signUp())));
		assertNotFound(send("GET", path, null, creatorToken));
		assertNotFound(send("GET", "/posts/" + Long.MAX_VALUE + "/" + copy, null, tokenOf(signUp())));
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

	@Test
	@DisplayName("T22 수정 뒤 다른 독자가 구매함")
	void newPurchaseAfterUpdateMovesOwnedCopy() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		String readerA = tokenOf(readerWith(5_000));
		String readerB = tokenOf(readerWith(5_000));

		send("POST", "/posts/" + postId + "/purchase", null, readerA);
		update(creatorToken, postId, "제목 2", "본문 2", 1_000);
		assertThat(copyOf(postId, "owned-copy", readerA)).isEqualTo(copyBody(postId, 1));

		send("POST", "/posts/" + postId + "/purchase", null, readerB);

		assertThat(copyOf(postId, "owned-copy", readerA)).isEqualTo(copyBody(postId, 2));
		assertThat(copyOf(postId, "purchased-copy", readerA)).isEqualTo(copyBody(postId, 1));
		assertThat(copyOf(postId, "owned-copy", readerB)).isEqualTo(copyBody(postId, 2));
		assertThat(copyOf(postId, "purchased-copy", readerB)).isEqualTo(copyBody(postId, 2));
		assertThat(revisionCountOf(postId)).isEqualTo(2);
	}

	@Test
	@DisplayName("구매가 없었던 내용에는 판이 없다")
	void noRevisionForUnpurchasedContent() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		String readerA = tokenOf(readerWith(5_000));
		String readerB = tokenOf(readerWith(5_000));
		send("POST", "/posts/" + postId + "/purchase", null, readerA);
		update(creatorToken, postId, "제목 2", "본문 2", 1_000);
		send("POST", "/posts/" + postId + "/purchase", null, readerB);

		update(creatorToken, postId, "제목 3", "본문 3", 1_000);
		update(creatorToken, postId, "제목 4", "본문 4", 1_000);
		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerWith(5_000)));

		assertThat(jdbc.queryForList("select revision from post_revision where post_id = ? order by revision",
				Long.class, postId))
			.containsExactly(1L, 2L, 4L);
		assertThat(copyOf(postId, "owned-copy", readerA)).isEqualTo(copyBody(postId, 4));
		assertThat(copyOf(postId, "purchased-copy", readerA)).isEqualTo(copyBody(postId, 1));
		assertThat(copyOf(postId, "purchased-copy", readerB)).isEqualTo(copyBody(postId, 2));
	}

	@Test
	@DisplayName("T25 고친 글을 서로 다른 독자 10명이 동시에 처음 구매")
	void concurrentFirstPurchasesOfUpdatedPost() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		String firstReader = tokenOf(readerWith(5_000));
		send("POST", "/posts/" + postId + "/purchase", null, firstReader);
		update(creatorToken, postId, "제목 2", "본문 2", 1_000);
		List<String> readers = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			readers.add(tokenOf(readerWith(5_000)));
		}

		List<Integer> statuses = purchaseAtOnce(postId, readers).stream().map(HttpResponse::statusCode).toList();

		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(statuses).as("응답 상태").containsOnly(200);
			softly.assertThat(jdbc.queryForObject("select count(*) from post_revision where post_id = ? and revision = 2",
					Long.class, postId)).as("(글, 2) 판 줄 수").isEqualTo(1);
			softly.assertThat(revisionCountOf(postId)).as("그 글의 판 줄 수").isEqualTo(2);
			softly.assertThat(jdbc.queryForObject("select count(*) from purchase where post_id = ?", Long.class, postId))
				.as("purchase 줄 수").isEqualTo(11);
			softly.assertThat(jdbc.queryForList("select revision from post_access where post_id = ? order by id",
					Long.class, postId))
				.as("post_access가 가리키는 판").containsExactly(1L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L, 2L);
		});
		for (String reader : readers) {
			assertThat(copyOf(postId, "owned-copy", reader)).isEqualTo(copyBody(postId, 2));
		}
		assertThat(copyOf(postId, "owned-copy", firstReader)).isEqualTo(copyBody(postId, 2));
		assertThat(copyOf(postId, "purchased-copy", firstReader)).isEqualTo(copyBody(postId, 1));
	}

	@Test
	@DisplayName("T6 구매 뒤 글이 삭제됨(계속 제공)")
	void keepsOwnedCopyOfDeletedPostWhenPermanent() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		String readerToken = tokenOf(readerWith(5_000));
		send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		delete(creatorToken, postId);

		assertThat(send("GET", "/posts/" + postId, null, readerToken).statusCode()).isEqualTo(404);
		String expected = copyBody(postId, 1, "PERMANENT", null);
		assertThat(copyOf(postId, "owned-copy", readerToken)).isEqualTo(expected);
		assertThat(copyOf(postId, "purchased-copy", readerToken)).isEqualTo(expected);
		clock.set(deletedAtOf(postId).atZone(ZoneOffset.UTC).plusYears(100).toInstant());
		assertThat(copyOf(postId, "owned-copy", readerToken)).isEqualTo(expected);
		assertThat(copyOf(postId, "purchased-copy", readerToken)).isEqualTo(expected);
		assertNotFound(send("GET", "/posts/" + postId + "/owned-copy", null, tokenOf(signUp())));
	}

	@Test
	@DisplayName("T23 기간 한정으로 산 글이 삭제됨")
	void hidesLimitedOwnedCopyFromFourteenDaysAfterDeletion() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		changeAccessPeriod(creatorToken, postId, "LIMITED");
		String readerToken = tokenOf(readerWith(5_000));
		send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		assertThat(copyOf(postId, "owned-copy", readerToken)).isEqualTo(copyBody(postId, 1, "LIMITED", null));

		delete(creatorToken, postId);
		Instant expiresAt = deletedAtOf(postId).plus(Duration.ofDays(14));

		clock.set(expiresAt.minus(1, ChronoUnit.MICROS));
		String expected = copyBody(postId, 1, "LIMITED", expiresAt);
		assertThat(copyOf(postId, "owned-copy", readerToken)).isEqualTo(expected);
		assertThat(copyOf(postId, "purchased-copy", readerToken)).isEqualTo(expected);
		clock.set(expiresAt);
		assertGone(send("GET", "/posts/" + postId + "/owned-copy", null, readerToken));
		assertGone(send("GET", "/posts/" + postId + "/purchased-copy", null, readerToken));
	}

	@Test
	@DisplayName("글이 삭제되기 전에는 기간이 흐르지 않는다")
	void limitedPeriodDoesNotRunBeforeDeletion() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		changeAccessPeriod(creatorToken, postId, "LIMITED");
		String readerToken = tokenOf(readerWith(5_000));
		send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		clock.set(Instant.now().plus(Duration.ofDays(100)));

		assertThat(copyOf(postId, "owned-copy", readerToken)).isEqualTo(copyBody(postId, 1, "LIMITED", null));
	}

	@Test
	@DisplayName("T24 구매 뒤 채널의 열람 기간이 바뀜")
	void appliesAccessPeriodAtPurchase() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		long readerA = readerWith(5_000);
		long readerB = readerWith(5_000);
		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerA));
		changeAccessPeriod(creatorToken, postId, "LIMITED");
		send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerB));

		assertThat(accessPeriodOf(readerA, postId)).isEqualTo("PERMANENT");
		assertThat(accessPeriodOf(readerB, postId)).isEqualTo("LIMITED");
		delete(creatorToken, postId);
		clock.set(deletedAtOf(postId).plus(Duration.ofDays(14)));
		assertThat(copyOf(postId, "owned-copy", tokenOf(readerA))).isEqualTo(copyBody(postId, 1));
		assertGone(send("GET", "/posts/" + postId + "/owned-copy", null, tokenOf(readerB)));
		clock.reset();

		String otherCreatorToken = tokenOf(signUp());
		long otherPostId = writePost(otherCreatorToken, "제목 1", "본문 1", 1_000);
		changeAccessPeriod(otherCreatorToken, otherPostId, "LIMITED");
		long readerC = readerWith(5_000);
		long readerD = readerWith(5_000);
		send("POST", "/posts/" + otherPostId + "/purchase", null, tokenOf(readerC));
		changeAccessPeriod(otherCreatorToken, otherPostId, "PERMANENT");
		send("POST", "/posts/" + otherPostId + "/purchase", null, tokenOf(readerD));

		assertThat(accessPeriodOf(readerC, otherPostId)).isEqualTo("LIMITED");
		assertThat(accessPeriodOf(readerD, otherPostId)).isEqualTo("PERMANENT");
		delete(otherCreatorToken, otherPostId);
		clock.set(deletedAtOf(otherPostId).plus(Duration.ofDays(14)));
		assertGone(send("GET", "/posts/" + otherPostId + "/owned-copy", null, tokenOf(readerC)));
		assertThat(copyOf(otherPostId, "owned-copy", tokenOf(readerD))).isEqualTo(copyBody(otherPostId, 1));
	}

	@Test
	@DisplayName("기간이 지나도 줄은 남는다")
	void keepsRowsAfterPeriodEnds() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		changeAccessPeriod(creatorToken, postId, "LIMITED");
		String readerToken = tokenOf(readerWith(5_000));
		HttpResponse<String> first = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		delete(creatorToken, postId);
		clock.set(deletedAtOf(postId).plus(Duration.ofDays(14)));
		assertGone(send("GET", "/posts/" + postId + "/owned-copy", null, readerToken));

		assertThat(countOf("purchase", postId)).isEqualTo(1);
		assertThat(countOf("post_access", postId)).isEqualTo(1);
		assertThat(countOf("post_revision", postId)).isEqualTo(1);
		HttpResponse<String> again = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		assertThat(again.statusCode()).isEqualTo(200);
		assertThat(again.body()).isEqualTo(first.body());
	}

	@Test
	@DisplayName("수정 뒤 새 구매 없이 삭제되면 소장본은 고치기 전 내용이다")
	void keepsPurchasedContentWhenUpdatedThenDeleted() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, "제목 1", "본문 1", 1_000);
		String readerToken = tokenOf(readerWith(5_000));
		send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		update(creatorToken, postId, "제목 2", "본문 2", 1_000);
		delete(creatorToken, postId);

		assertThat(copyOf(postId, "owned-copy", readerToken)).isEqualTo(copyBody(postId, 1));
		assertThat(copyOf(postId, "purchased-copy", readerToken)).isEqualTo(copyBody(postId, 1));
		// 고친 내용은 아무도 사지 않아서 판이 없다.
		assertThat(revisionCountOf(postId)).isEqualTo(1);
	}

	// PurchaseTests의 동시 구매와 같은 방법이다. 스레드마다 다른 독자가 래치에서 기다렸다가 한꺼번에 같은 글을 산다.
	private List<HttpResponse<String>> purchaseAtOnce(long postId, List<String> tokens) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService executor = Executors.newFixedThreadPool(tokens.size())) {
			List<Future<HttpResponse<String>>> futures = new ArrayList<>();
			for (String token : tokens) {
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

	private static void assertNotFound(HttpResponse<String> response) {
		assertThat(response.statusCode()).isEqualTo(404);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	private static void assertGone(HttpResponse<String> response) {
		assertThat(response.statusCode()).isEqualTo(410);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	// 글의 채널의 열람 기간을 바꾼다. 테스트의 채널은 이름이 모두 "내 채널"이다.
	private void changeAccessPeriod(String creatorToken, long postId, String accessPeriod) throws Exception {
		long channelId = jdbc.queryForObject("select channel_id from post where id = ?", Long.class, postId);
		assertThat(send("PUT", "/channels/" + channelId, """
			{"name":"내 채널","accessPeriod":"%s"}""".formatted(accessPeriod), creatorToken).statusCode())
			.isEqualTo(200);
	}

	private String accessPeriodOf(long readerId, long postId) {
		return jdbc.queryForObject("select access_period from post_access where reader_id = ? and post_id = ?",
				String.class, readerId, postId);
	}

	private long countOf(String table, long postId) {
		return jdbc.queryForObject("select count(*) from " + table + " where post_id = ?", Long.class, postId);
	}

	private void update(String creatorToken, long postId, String title, String body, long price) throws Exception {
		assertThat(send("PUT", "/posts/" + postId, """
			{"title":"%s","body":"%s","price":%d}""".formatted(title, body, price), creatorToken).statusCode())
			.isEqualTo(200);
	}

	// 200이 아니면 본문 비교 전에 실패한다.
	private String copyOf(long postId, String copy, String token) throws Exception {
		HttpResponse<String> response = send("GET", "/posts/" + postId + "/" + copy, null, token);
		assertThat(response.statusCode()).as(copy).isEqualTo(200);
		return response.body();
	}

	// 테스트의 글은 내용 n의 제목과 본문을 "제목 n", "본문 n"으로 둔다. 계속 제공으로 산 독자의 응답이다.
	private static String copyBody(long postId, int n) {
		return copyBody(postId, n, "PERMANENT", null);
	}

	private static String copyBody(long postId, int n, String accessPeriod, Instant expiresAt) {
		return "{\"postId\":%d,\"title\":\"제목 %d\",\"body\":\"본문 %d\",\"accessPeriod\":\"%s\",\"expiresAt\":%s}"
			.formatted(postId, n, n, accessPeriod, expiresAt == null ? "null" : "\"" + expiresAt + "\"");
	}

	private void delete(String creatorToken, long postId) throws Exception {
		assertThat(send("DELETE", "/posts/" + postId, null, creatorToken).statusCode()).isEqualTo(204);
	}

	// 시각은 UTC로 저장된다.
	private Instant deletedAtOf(long postId) {
		return jdbc.queryForObject("select deleted_at from post where id = ?", LocalDateTime.class, postId)
			.toInstant(ZoneOffset.UTC);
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
