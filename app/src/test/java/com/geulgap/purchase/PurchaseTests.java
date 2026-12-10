package com.geulgap.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import org.assertj.core.api.SoftAssertions;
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
class PurchaseTests {

	// PointTests도 같은 MySQL에 CHARGE 내역을 넣고 source_id를 1부터 센다. (type, source_id) 유일 제약에 걸리지 않게 아주 큰 수부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(1_000_000_000_000L);

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("잔액 5,000인 독자가 1,000원짜리 글을 사면 200이고 잔액 4,000, 구매 한 줄, PURCHASE 포인트 내역 한 줄이 남는다")
	void purchases() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);

		HttpResponse<String> response = send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		assertThat(response.statusCode()).isEqualTo(200);
		long purchaseId = idOf(response.body());
		assertThat(response.body()).matches(
				"\\{\"id\":%d,\"postId\":%d,\"price\":1000,\"createdAt\":\"[^\"]+\"}".formatted(purchaseId, postId));
		assertThat(balanceOf(readerId)).isEqualTo(4_000);
		assertThat(jdbc.queryForMap("select reader_id, post_id, price, creator_id from purchase where id = ?", purchaseId))
			.isEqualTo(Map.of("reader_id", readerId, "post_id", postId, "price", 1_000L, "creator_id", creatorId));
		assertThat(jdbc.queryForList("""
				select type, amount, balance_after, source_id from point_history
				where member_id = ? and type = 'PURCHASE'""", readerId))
			.containsExactly(Map.of("type", "PURCHASE", "amount", -1_000L, "balance_after", 4_000L, "source_id", purchaseId));
		assertThat(send("GET", "/points/histories", null, readerToken).body())
			.contains("\"type\":\"PURCHASE\",\"amount\":-1000,\"balanceAfter\":4000,");
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("T7 구매 뒤 가격이 바뀜: 1,000원에 산 뒤 창작자가 가격을 2,000으로 고쳐도 구매의 가격은 1,000이다")
	void keepsPriceAtPurchase() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);

		HttpResponse<String> first = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		long purchaseId = idOf(first.body());
		HttpResponse<String> update = send("PUT", "/posts/" + postId, """
			{"title":"유료 글","body":"본문","price":2000}""", creatorToken);

		assertThat(update.statusCode()).isEqualTo(200);
		assertThat(jdbc.queryForObject("select price from purchase where id = ?", Long.class, purchaseId)).isEqualTo(1_000);

		long otherReaderId = signUp();
		addCharge(otherReaderId, 5_000);
		HttpResponse<String> other = send("POST", "/posts/" + postId + "/purchase", null, tokenOf(otherReaderId));

		assertThat(other.statusCode()).isEqualTo(200);
		assertThat(other.body()).contains("\"price\":2000,");
		assertThat(balanceOf(otherReaderId)).isEqualTo(3_000);

		HttpResponse<String> again = send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		assertThat(again.statusCode()).isEqualTo(200);
		assertThat(again.body()).isEqualTo(first.body()).contains("\"price\":1000,");
		assertThat(balanceOf(readerId)).isEqualTo(4_000);
		assertBalanceMatchesHistories(readerId);
		assertBalanceMatchesHistories(otherReaderId);
	}

	@Test
	@DisplayName("잔액이 0이어도 이미 구매한 글의 구매 요청은 200이고 기존 구매를 준다")
	void returnsPurchaseWhenBalanceIsZero() throws Exception {
		long postId = writePost(tokenOf(signUp()), 1_000);
		long readerId = signUp();
		addCharge(readerId, 1_000);
		String readerToken = tokenOf(readerId);

		HttpResponse<String> first = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		HttpResponse<String> again = send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		assertThat(again.statusCode()).isEqualTo(200);
		assertThat(again.body()).isEqualTo(first.body());
		assertThat(purchaseCountOf(readerId)).isEqualTo(1);
		assertThat(balanceOf(readerId)).isZero();
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("구매한 뒤 글이 삭제돼도 다시 온 구매 요청은 200이고 기존 구매를 준다")
	void returnsPurchaseAfterPostIsDeleted() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);
		long otherReaderId = signUp();
		addCharge(otherReaderId, 5_000);

		HttpResponse<String> first = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		send("DELETE", "/posts/" + postId, null, creatorToken);
		HttpResponse<String> again = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		HttpResponse<String> other = send("POST", "/posts/" + postId + "/purchase", null, tokenOf(otherReaderId));

		assertThat(again.statusCode()).isEqualTo(200);
		assertThat(again.body()).isEqualTo(first.body());
		assertThat(purchaseCountOf(readerId)).isEqualTo(1);
		assertThat(balanceOf(readerId)).isEqualTo(4_000);
		assertThat(other.statusCode()).isEqualTo(404);
		assertThat(purchaseCountOf(otherReaderId)).isZero();
		assertThat(balanceOf(otherReaderId)).isEqualTo(5_000);
		assertBalanceMatchesHistories(readerId);
		assertBalanceMatchesHistories(otherReaderId);
	}

	@Test
	@DisplayName("구매한 뒤 창작자가 글을 무료로 고쳐도 다시 온 구매 요청은 200이고 기존 구매를 준다")
	void returnsPurchaseAfterPostBecomesFree() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);

		HttpResponse<String> first = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		HttpResponse<String> update = send("PUT", "/posts/" + postId, """
			{"title":"유료 글","body":"본문","price":0}""", creatorToken);
		HttpResponse<String> again = send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		assertThat(update.statusCode()).isEqualTo(200);
		assertThat(again.statusCode()).isEqualTo(200);
		assertThat(again.body()).isEqualTo(first.body()).contains("\"price\":1000,");
		assertThat(purchaseCountOf(readerId)).isEqualTo(1);
		assertThat(balanceOf(readerId)).isEqualTo(4_000);
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("잔액 500인 독자가 1,000원짜리 글을 사면 409이고 잔액, 구매, 포인트 내역이 그대로다")
	void rejectsWhenBalanceIsShort() throws Exception {
		long postId = writePost(tokenOf(signUp()), 1_000);
		long readerId = signUp();
		addCharge(readerId, 500);

		HttpResponse<String> response = send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerId));

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(balanceOf(readerId)).isEqualTo(500);
		assertThat(purchaseCountOf(readerId)).isZero();
		assertThat(purchaseHistoryCountOf(readerId)).isZero();
		assertThat(postAccessCountOf(readerId, postId)).isZero();
		assertThat(send("GET", "/posts/" + postId, null, tokenOf(readerId)).body()).contains("\"body\":null");
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("잔액 1,000인 독자가 1,000원짜리 글을 사면 200이고 잔액 0이다")
	void purchasesWithExactBalance() throws Exception {
		long postId = writePost(tokenOf(signUp()), 1_000);
		long readerId = signUp();
		addCharge(readerId, 1_000);

		HttpResponse<String> response = send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerId));

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(balanceOf(readerId)).isZero();
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("없는 글과 삭제된 글을 사면 404이고 잔액과 구매가 그대로다")
	void rejectsMissingOrDeletedPost() throws Exception {
		String creatorToken = tokenOf(signUp());
		long deletedId = writePost(creatorToken, 1_000);
		send("DELETE", "/posts/" + deletedId, null, creatorToken);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);

		HttpResponse<String> missing = send("POST", "/posts/" + Long.MAX_VALUE + "/purchase", null, readerToken);
		HttpResponse<String> deleted = send("POST", "/posts/" + deletedId + "/purchase", null, readerToken);

		assertThat(missing.statusCode()).isEqualTo(404);
		assertThat(deleted.statusCode()).isEqualTo(404);
		assertThat(balanceOf(readerId)).isEqualTo(5_000);
		assertThat(purchaseCountOf(readerId)).isZero();
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("T8 유료 글 상세 조회")
	void showsBodyToReaderWithAccess() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);
		send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		HttpResponse<String> anonymous = send("GET", "/posts/" + postId, null, null);
		HttpResponse<String> notPurchased = send("GET", "/posts/" + postId, null, tokenOf(signUp()));
		HttpResponse<String> purchased = send("GET", "/posts/" + postId, null, readerToken);
		HttpResponse<String> creator = send("GET", "/posts/" + postId, null, creatorToken);

		assertThat(anonymous.statusCode()).isEqualTo(200);
		assertThat(anonymous.body()).contains("\"title\":\"유료 글\"", "\"price\":1000,", "\"body\":null");
		assertThat(notPurchased.statusCode()).isEqualTo(200);
		assertThat(notPurchased.body()).contains("\"title\":\"유료 글\"", "\"price\":1000,", "\"body\":null");
		assertThat(purchased.statusCode()).isEqualTo(200);
		assertThat(purchased.body()).contains("\"body\":\"본문\"");
		assertThat(creator.statusCode()).isEqualTo(200);
		assertThat(creator.body()).contains("\"body\":\"본문\"");
	}

	@Test
	@DisplayName("독자 A가 산 글을 독자 B가 보면 body가 null이다. 구매 뒤 창작자가 가격을 고쳐도 A는 본문을 본다")
	void showsBodyOnlyToPurchasedReader() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerAId = signUp();
		addCharge(readerAId, 5_000);
		String readerAToken = tokenOf(readerAId);
		send("POST", "/posts/" + postId + "/purchase", null, readerAToken);

		HttpResponse<String> readerB = send("GET", "/posts/" + postId, null, tokenOf(signUp()));
		HttpResponse<String> update = send("PUT", "/posts/" + postId, """
			{"title":"유료 글","body":"본문","price":2000}""", creatorToken);
		HttpResponse<String> readerA = send("GET", "/posts/" + postId, null, readerAToken);

		assertThat(readerB.body()).contains("\"body\":null");
		assertThat(update.statusCode()).isEqualTo(200);
		assertThat(readerA.body()).contains("\"price\":2000,", "\"body\":\"본문\"");
	}

	// 삭제된 글을 구매한 독자가 보는 길은 글 상세가 아니라 소장본과 구매본 경로(/posts/{id}/owned-copy, /purchased-copy)다.
	@Test
	@DisplayName("구매한 글이 삭제되면 구매한 독자에게도 글 상세가 404다")
	void hidesDeletedPostFromPurchasedReader() throws Exception {
		String creatorToken = tokenOf(signUp());
		long postId = writePost(creatorToken, 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);
		assertThat(send("POST", "/posts/" + postId + "/purchase", null, readerToken).statusCode()).isEqualTo(200);

		send("DELETE", "/posts/" + postId, null, creatorToken);

		assertThat(send("GET", "/posts/" + postId, null, readerToken).statusCode()).isEqualTo(404);
	}

	@Test
	@DisplayName("T5 자기 글을 구매")
	void rejectsOwnPost() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		long postId = writePost(creatorToken, 1_000);
		addCharge(creatorId, 5_000);

		HttpResponse<String> response = send("POST", "/posts/" + postId + "/purchase", null, creatorToken);

		assertThat(response.statusCode()).isEqualTo(403);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(purchaseCountOf(creatorId)).isZero();
		assertThat(balanceOf(creatorId)).isEqualTo(5_000);
		assertThat(purchaseHistoryCountOf(creatorId)).isZero();
		assertThat(postAccessCountOf(creatorId, postId)).isZero();
		assertThat(send("GET", "/posts/" + postId, null, creatorToken).body()).contains("\"body\":\"본문\"");
		assertBalanceMatchesHistories(creatorId);
	}

	@Test
	@DisplayName("무료 글을 사면 409이고 구매와 포인트 내역이 생기지 않는다")
	void rejectsFreePost() throws Exception {
		long postId = writePost(tokenOf(signUp()), 0);
		long readerId = signUp();
		addCharge(readerId, 5_000);

		HttpResponse<String> response = send("POST", "/posts/" + postId + "/purchase", null, tokenOf(readerId));

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(purchaseCountOf(readerId)).isZero();
		assertThat(purchaseHistoryCountOf(readerId)).isZero();
		assertThat(balanceOf(readerId)).isEqualTo(5_000);
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("삭제된 자기 글은 404이고, 자기 무료 글은 403이다")
	void checksNotFoundThenOwnPostThenFree() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		long deletedId = writePost(creatorToken, 1_000);
		send("DELETE", "/posts/" + deletedId, null, creatorToken);
		long freeId = writePost(creatorToken, 0);
		addCharge(creatorId, 5_000);

		HttpResponse<String> deleted = send("POST", "/posts/" + deletedId + "/purchase", null, creatorToken);
		HttpResponse<String> free = send("POST", "/posts/" + freeId + "/purchase", null, creatorToken);

		assertThat(deleted.statusCode()).isEqualTo(404);
		assertThat(free.statusCode()).isEqualTo(403);
		assertThat(purchaseCountOf(creatorId)).isZero();
		assertThat(balanceOf(creatorId)).isEqualTo(5_000);
		assertBalanceMatchesHistories(creatorId);
	}

	@Test
	@DisplayName("토큰이 없으면 401이다")
	void rejectsWithoutToken() throws Exception {
		long postId = writePost(tokenOf(signUp()), 1_000);

		assertThat(send("POST", "/posts/" + postId + "/purchase", null, null).statusCode()).isEqualTo(401);
		assertThat(jdbc.queryForObject("select count(*) from purchase where post_id = ?", Long.class, postId)).isZero();
	}

	@Test
	@DisplayName("T1 잔액 10,000인 독자가 1,000원짜리 서로 다른 글 10개를 동시에 구매")
	void purchasesConcurrentlyWithEnoughBalance() throws Exception {
		List<Long> postIds = writePosts(tokenOf(signUp()), 10, 1_000);
		long readerId = signUp();
		addCharge(readerId, 10_000);

		List<Integer> statuses = purchaseAtOnce(tokenOf(readerId), postIds).stream().map(HttpResponse::statusCode).toList();

		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(statuses).as("응답 상태").containsOnly(200);
			softly.assertThat(purchaseCountOf(readerId)).as("purchase 줄 수").isEqualTo(10);
			softly.assertThat(balanceOf(readerId)).as("잔액").isZero();
			softly.assertThat(purchaseHistoryCountOf(readerId)).as("PURCHASE 내역 줄 수").isEqualTo(10);
			softly.assertThat(balanceOf(readerId)).as("잔액 = 포인트 내역 금액의 합").isEqualTo(historySumOf(readerId));
			softly.assertThat(balanceOf(readerId)).as("잔액 ≥ 0").isNotNegative();
		});
	}

	@Test
	@DisplayName("T2 잔액 1,000인 독자가 1,000원짜리 서로 다른 글 10개를 동시에 구매")
	void purchasesConcurrentlyWithBalanceForOne() throws Exception {
		List<Long> postIds = writePosts(tokenOf(signUp()), 10, 1_000);
		long readerId = signUp();
		addCharge(readerId, 1_000);

		List<Integer> statuses = purchaseAtOnce(tokenOf(readerId), postIds).stream().map(HttpResponse::statusCode).toList();

		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(statuses).as("응답 상태").containsExactlyInAnyOrder(200, 409, 409, 409, 409, 409, 409, 409, 409, 409);
			softly.assertThat(purchaseCountOf(readerId)).as("purchase 줄 수").isEqualTo(1);
			softly.assertThat(balanceOf(readerId)).as("잔액").isZero();
			softly.assertThat(purchaseHistoryCountOf(readerId)).as("PURCHASE 내역 줄 수").isEqualTo(1);
			softly.assertThat(balanceOf(readerId)).as("잔액 = 포인트 내역 금액의 합").isEqualTo(historySumOf(readerId));
			softly.assertThat(balanceOf(readerId)).as("잔액 ≥ 0").isNotNegative();
		});
	}

	@Test
	@DisplayName("T3 같은 글에 대한 구매 요청 10개가 동시에 옴")
	void purchasesSamePostConcurrently() throws Exception {
		long postId = writePost(tokenOf(signUp()), 1_000);
		long readerId = signUp();
		addCharge(readerId, 10_000);

		List<HttpResponse<String>> responses = purchaseAtOnce(tokenOf(readerId), Collections.nCopies(10, postId));

		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(responses).as("응답 상태").extracting(HttpResponse::statusCode).containsOnly(200);
			softly.assertThat(responses).as("응답 본문").extracting(HttpResponse::body).containsOnly(responses.getFirst().body());
			softly.assertThat(purchaseCountOf(readerId)).as("purchase 줄 수").isEqualTo(1);
			softly.assertThat(balanceOf(readerId)).as("잔액").isEqualTo(9_000);
			softly.assertThat(postAccessCountOf(readerId, postId)).as("post_access 줄 수").isEqualTo(1);
			softly.assertThat(purchaseHistoryCountOf(readerId)).as("PURCHASE 내역 줄 수").isEqualTo(1);
			softly.assertThat(balanceOf(readerId)).as("잔액 = 포인트 내역 금액의 합").isEqualTo(historySumOf(readerId));
			softly.assertThat(balanceOf(readerId)).as("잔액 ≥ 0").isNotNegative();
		});
	}

	@Test
	@DisplayName("T4 같은 글을 차례로 두 번 구매")
	void purchasesSamePostTwice() throws Exception {
		long postId = writePost(tokenOf(signUp()), 1_000);
		long readerId = signUp();
		addCharge(readerId, 5_000);
		String readerToken = tokenOf(readerId);

		HttpResponse<String> first = send("POST", "/posts/" + postId + "/purchase", null, readerToken);
		HttpResponse<String> second = send("POST", "/posts/" + postId + "/purchase", null, readerToken);

		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(first.statusCode()).as("첫 응답 상태").isEqualTo(200);
			softly.assertThat(second.statusCode()).as("두 번째 응답 상태").isEqualTo(200);
			softly.assertThat(second.body()).as("두 번째 응답 본문").isEqualTo(first.body());
			softly.assertThat(purchaseCountOf(readerId)).as("purchase 줄 수").isEqualTo(1);
			softly.assertThat(balanceOf(readerId)).as("잔액").isEqualTo(4_000);
			softly.assertThat(postAccessCountOf(readerId, postId)).as("post_access 줄 수").isEqualTo(1);
			softly.assertThat(purchaseHistoryCountOf(readerId)).as("PURCHASE 내역 줄 수").isEqualTo(1);
			softly.assertThat(balanceOf(readerId)).as("잔액 = 포인트 내역 금액의 합").isEqualTo(historySumOf(readerId));
			softly.assertThat(balanceOf(readerId)).as("잔액 ≥ 0").isNotNegative();
		});
	}

	// 스레드 10개가 래치에서 기다렸다가 한꺼번에 구매 요청을 보낸다. 응답을 postIds의 순서대로 돌려준다.
	private List<HttpResponse<String>> purchaseAtOnce(String token, List<Long> postIds) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		try (ExecutorService executor = Executors.newFixedThreadPool(postIds.size())) {
			List<Future<HttpResponse<String>>> futures = new ArrayList<>();
			for (long postId : postIds) {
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

	private long purchaseCountOf(long readerId) {
		return jdbc.queryForObject("select count(*) from purchase where reader_id = ?", Long.class, readerId);
	}

	private long postAccessCountOf(long readerId, long postId) {
		return jdbc.queryForObject("select count(*) from post_access where reader_id = ? and post_id = ?",
				Long.class, readerId, postId);
	}

	private long purchaseHistoryCountOf(long memberId) {
		return jdbc.queryForObject("select count(*) from point_history where member_id = ? and type = 'PURCHASE'",
				Long.class, memberId);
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

	// 다른 회원이 채널을 열고 쓴 글이다.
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
