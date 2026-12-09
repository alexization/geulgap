package com.geulgap.charge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.geulgap.TestcontainersConfiguration;
import com.geulgap.auth.AccessTokenIssuer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;

@Import(TestcontainersConfiguration.class)
// 응답 타임아웃 테스트가 3초씩 기다리지 않게 줄인다.
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "spring.http.clients.read-timeout=500ms")
class ChargeTests {

	// 가짜 PG. 받은 요청을 기록하고, 응답은 테스트마다 갈아 끼운 핸들러가 정한다.
	// 승인 요청의 핸들러는 본문을, 조회의 핸들러는 주문번호를 받는다.
	interface PgHandler {

		void handle(HttpExchange exchange, String bodyOrOrderId) throws IOException;

	}

	// 승인 요청(POST)의 본문만 담는다.
	static final List<String> pgRequests = new CopyOnWriteArrayList<>();

	// 조회(GET)한 주문번호를 담는다.
	static final List<String> pgLookups = new CopyOnWriteArrayList<>();

	static volatile PgHandler pgHandler;

	static volatile PgHandler pgLookupHandler;

	// 연결 실패 테스트가 내렸다가 같은 포트에 다시 띄운다.
	static volatile HttpServer pg = startPg(0);

	@DynamicPropertySource
	static void pgBaseUrl(DynamicPropertyRegistry registry) {
		registry.add("geulgap.pg.base-url", () -> "http://localhost:" + pg.getAddress().getPort());
	}

	@AfterAll
	static void stopPg() {
		pg.stop(0);
	}

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Autowired
	ChargeRecovery chargeRecovery;

	@Autowired
	ApplicationContext context;

	@Value("${local.server.port}")
	int port;

	@BeforeEach
	void resetPg() {
		pgRequests.clear();
		pgLookups.clear();
		pgHandler = (exchange, body) -> respondPayment(exchange, body, "APPROVED");
		pgLookupHandler = (exchange, orderId) -> respond(exchange, 404, "{}");
		// 앞 테스트들이 남긴 대기가 1분이 지나면 복구 작업의 대상이 되어 조회 건수를 흐린다.
		jdbc.update("delete from charge where status = 'PENDING'");
	}

	@Test
	@DisplayName("T9 충전 정상")
	void chargesWhenPgApproves() throws Exception {
		long memberId = signUp();

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		long chargeId = idOf(response.body());
		assertThat(response.body()).matches(
				"\\{\"id\":%d,\"amount\":10000,\"status\":\"COMPLETED\",\"createdAt\":\"[^\"]+\"}".formatted(chargeId));
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertThat(jdbc.queryForList(
				"select type, amount, balance_after, source_id from point_history where member_id = ?", memberId))
			.containsExactly(Map.of("type", "CHARGE", "amount", 10_000L, "balance_after", 10_000L,
					"source_id", chargeId));
		assertThat(pgRequests).containsExactly("""
			{"orderId":"%d","amount":10000}""".formatted(chargeId));
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T9 가짜 PG가 승인 요청을 받은 순간 그 충전은 이미 커밋된 PENDING이다")
	void commitsPendingChargeBeforeCallingPg() throws Exception {
		long memberId = signUp();
		AtomicReference<String> statusSeenByPg = new AtomicReference<>();
		pgHandler = (exchange, body) -> {
			// app과 다른 커넥션으로 읽는다. 보인다는 것은 트랜잭션 1이 PG 호출 전에 커밋됐다는 뜻이다.
			statusSeenByPg.set(jdbc.queryForObject("select status from charge where id = ?", String.class,
					Long.parseLong(orderIdOf(body))));
			respondPayment(exchange, body, "APPROVED");
		};

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(statusSeenByPg).hasValue("PENDING");
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T10 PG가 거절")
	void failsWhenPgDeclines() throws Exception {
		long memberId = signUp();
		pgHandler = (exchange, body) -> respondPayment(exchange, body, "DECLINED");

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"FAILED\"");
		assertThat(jdbc.queryForObject("select status from charge where id = ?", String.class,
				idOf(response.body())))
			.isEqualTo("FAILED");
		assertThat(balanceOf(memberId)).isZero();
		assertThat(historyCountOf(memberId)).isZero();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("멱등 키가 다른 충전을 두 번 하면 잔액이 합이고 둘째 포인트 내역의 변동 뒤 잔액이 누적이다")
	void accumulatesTwoCharges() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);

		charge(token, UUID.randomUUID().toString(), """
			{"amount":10000}""");
		charge(token, UUID.randomUUID().toString(), """
			{"amount":3000}""");

		assertThat(balanceOf(memberId)).isEqualTo(13_000);
		assertThat(jdbc.queryForList("select balance_after from point_history where member_id = ? order by id",
				Long.class, memberId))
			.containsExactly(10_000L, 13_000L);
		assertBalanceMatchesHistories(memberId);
	}

	@ParameterizedTest
	@ValueSource(strings = { "{}", "{\"amount\":0}", "{\"amount\":999}", "{\"amount\":1500}", "{\"amount\":501000}",
			"{\"amount\":-1000}" })
	@DisplayName("금액이 없거나 1,000 미만, 500,000 초과, 1,000 단위가 아니면 400이고 충전도 PG 호출도 없다")
	void rejectsInvalidAmount(String body) throws Exception {
		long memberId = signUp();

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), body);

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(chargeCountOf(memberId)).isZero();
		assertThat(pgRequests).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(longs = { 1_000, 500_000 })
	@DisplayName("금액이 1,000이나 500,000이면 충전된다")
	void acceptsBoundaryAmounts(long amount) throws Exception {
		long memberId = signUp();

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":%d}""".formatted(amount));

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"COMPLETED\"");
		assertThat(balanceOf(memberId)).isEqualTo(amount);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("잔액 499,000에서 2,000을 충전하면 409이고 충전도 PG 호출도 없다. 1,000은 되고 잔액이 정확히 500,000이다")
	void rejectsChargeOverBalanceLimit() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		charge(token, UUID.randomUUID().toString(), """
			{"amount":499000}""");
		pgRequests.clear();

		HttpResponse<String> over = charge(token, UUID.randomUUID().toString(), """
			{"amount":2000}""");

		assertThat(over.statusCode()).isEqualTo(409);
		assertThat(over.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(chargeCountOf(memberId)).isOne();
		assertThat(pgRequests).isEmpty();

		HttpResponse<String> exact = charge(token, UUID.randomUUID().toString(), """
			{"amount":1000}""");

		assertThat(exact.statusCode()).isEqualTo(200);
		assertThat(balanceOf(memberId)).isEqualTo(500_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("토큰이 없으면 401, 멱등 키 헤더가 없으면 400이고 충전도 PG 호출도 없다")
	void rejectsWithoutTokenOrIdempotencyKey() throws Exception {
		long memberId = signUp();

		HttpResponse<String> noToken = charge(null, UUID.randomUUID().toString(), """
			{"amount":10000}""");
		HttpResponse<String> noKey = charge(tokenOf(memberId), null, """
			{"amount":10000}""");

		assertThat(noToken.statusCode()).isEqualTo(401);
		assertThat(noKey.statusCode()).isEqualTo(400);
		assertThat(noKey.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(chargeCountOf(memberId)).isZero();
		assertThat(pgRequests).isEmpty();
	}

	@Test
	@DisplayName("T13 같은 멱등 키로 충전 두 번(차례로)")
	void returnsSameChargeForSequentialRetry() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		String key = UUID.randomUUID().toString();

		HttpResponse<String> first = charge(token, key, """
			{"amount":10000}""");
		HttpResponse<String> second = charge(token, key, """
			{"amount":10000}""");

		assertThat(first.statusCode()).isEqualTo(200);
		assertThat(second.statusCode()).isEqualTo(200);
		assertThat(second.body()).isEqualTo(first.body());
		assertThat(chargeCountOf(memberId)).isOne();
		assertThat(pgRequests).hasSize(1);
		assertThat(historyCountOf(memberId)).isOne();
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T13 같은 멱등 키로 충전 두 번(동시에)")
	void returnsSameChargeForConcurrentRequests() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		String key = UUID.randomUUID().toString();
		pgHandler = (exchange, body) -> {
			try {
				Thread.sleep(300);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			respondPayment(exchange, body, "APPROVED");
		};

		List<HttpResponse<String>> responses;
		try (var executor = Executors.newFixedThreadPool(10)) {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<HttpResponse<String>>> futures = new ArrayList<>();
			for (int i = 0; i < 10; i++) {
				futures.add(executor.submit(() -> {
					start.await();
					return charge(token, key, """
						{"amount":10000}""");
				}));
			}
			start.countDown();
			responses = new ArrayList<>();
			for (Future<HttpResponse<String>> future : futures) {
				responses.add(future.get());
			}
		}

		assertThat(responses).extracting(HttpResponse::statusCode).containsOnly(200);
		long chargeId = idOf(responses.get(0).body());
		assertThat(responses).extracting((response) -> idOf(response.body())).containsOnly(chargeId);
		assertThat(responses).extracting(HttpResponse::body)
			.allMatch((body) -> body.contains("\"status\":\"COMPLETED\"") || body.contains("\"status\":\"PENDING\""));
		assertThat(jdbc.queryForList("select status from charge where member_id = ?", String.class, memberId))
			.containsExactly("COMPLETED");
		assertThat(pgRequests).hasSize(1);
		assertThat(historyCountOf(memberId)).isOne();
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("같은 멱등 키를 다른 금액으로 보내면 409이고 충전은 첫 금액 그대로다")
	void rejectsSameKeyWithDifferentAmount() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		String key = UUID.randomUUID().toString();
		charge(token, key, """
			{"amount":10000}""");

		HttpResponse<String> response = charge(token, key, """
			{"amount":20000}""");

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(jdbc.queryForList("select amount from charge where member_id = ?", Long.class, memberId))
			.containsExactly(10_000L);
		assertThat(pgRequests).hasSize(1);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("실패한 충전을 같은 멱등 키로 다시 요청하면 FAILED 그대로이고 PG를 다시 부르지 않는다")
	void returnsFailedChargeWithoutCallingPgAgain() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		String key = UUID.randomUUID().toString();
		pgHandler = (exchange, body) -> respondPayment(exchange, body, "DECLINED");
		HttpResponse<String> first = charge(token, key, """
			{"amount":10000}""");
		pgHandler = (exchange, body) -> respondPayment(exchange, body, "APPROVED");

		HttpResponse<String> retry = charge(token, key, """
			{"amount":10000}""");

		assertThat(retry.statusCode()).isEqualTo(200);
		assertThat(retry.body()).isEqualTo(first.body()).contains("\"status\":\"FAILED\"");
		assertThat(pgRequests).hasSize(1);
		assertThat(balanceOf(memberId)).isZero();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("다른 회원의 같은 멱등 키, 대소문자만 다른 멱등 키는 별개의 충전이다")
	void separatesKeysByMemberAndCase() throws Exception {
		long memberId = signUp();
		long otherId = signUp();
		String token = tokenOf(memberId);

		charge(token, "abc", """
			{"amount":10000}""");
		charge(tokenOf(otherId), "abc", """
			{"amount":10000}""");
		charge(token, "ABC", """
			{"amount":10000}""");

		assertThat(chargeCountOf(memberId)).isEqualTo(2);
		assertThat(chargeCountOf(otherId)).isOne();
		assertThat(balanceOf(memberId)).isEqualTo(20_000);
		assertThat(balanceOf(otherId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
		assertBalanceMatchesHistories(otherId);
	}

	@Test
	@DisplayName("잔액 0에서 500,000을 충전한 뒤 같은 멱등 키로 다시 요청하면 한도에 걸리지 않고 그 충전을 받는다")
	void retryIsNotCheckedAgainstBalanceLimit() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		String key = UUID.randomUUID().toString();
		HttpResponse<String> first = charge(token, key, """
			{"amount":500000}""");

		HttpResponse<String> retry = charge(token, key, """
			{"amount":500000}""");

		assertThat(retry.statusCode()).isEqualTo(200);
		assertThat(retry.body()).isEqualTo(first.body()).contains("\"status\":\"COMPLETED\"");
		assertThat(balanceOf(memberId)).isEqualTo(500_000);
		assertBalanceMatchesHistories(memberId);
	}

	@ParameterizedTest
	@ValueSource(strings = { "   ", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" })
	@DisplayName("멱등 키가 공백뿐이거나 65자면 400이고 충전도 PG 호출도 없다")
	void rejectsInvalidIdempotencyKey(String key) throws Exception {
		long memberId = signUp();

		HttpResponse<String> response = charge(tokenOf(memberId), key, """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(chargeCountOf(memberId)).isZero();
		assertThat(pgRequests).isEmpty();
	}

	@Test
	@DisplayName("멱등 키가 64자면 충전된다")
	void accepts64CharIdempotencyKey() throws Exception {
		long memberId = signUp();

		HttpResponse<String> response = charge(tokenOf(memberId), "a".repeat(64), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(chargeCountOf(memberId)).isOne();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T11 가짜 PG가 응답 타임아웃의 두 배 넘게 늦게 답하면 PENDING이고 다시 보내지 않는다")
	void leavesPendingOnResponseTimeout() throws Exception {
		long memberId = signUp();
		pgHandler = (exchange, body) -> {
			sleep(1500);
			respondPayment(exchange, body, "APPROVED");
		};

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"PENDING\"");
		assertThat(balanceOf(memberId)).isZero();
		assertThat(historyCountOf(memberId)).isZero();
		assertThat(pgRequests).hasSize(1);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("가짜 PG가 500을 한 번 준 뒤 승인하면 COMPLETED이고 받은 요청이 2건이다")
	void retriesOnceAfterServerError() throws Exception {
		long memberId = signUp();
		AtomicInteger calls = new AtomicInteger();
		pgHandler = (exchange, body) -> {
			if (calls.incrementAndGet() == 1) {
				respond(exchange, 500, "{}");
			}
			else {
				respondPayment(exchange, body, "APPROVED");
			}
		};

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"COMPLETED\"");
		assertThat(pgRequests).hasSize(2);
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("가짜 PG가 500을 계속 주면 PENDING이고 받은 요청이 3건이다(처음 1 + 재시도 2)")
	void leavesPendingWhenServerErrorPersists() throws Exception {
		long memberId = signUp();
		pgHandler = (exchange, body) -> respond(exchange, 500, "{}");

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"PENDING\"");
		assertThat(pgRequests).hasSize(3);
		assertThat(balanceOf(memberId)).isZero();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("가짜 PG를 내린 상태에서 충전하면 PENDING이고 잔액이 그대로다")
	void leavesPendingWhenPgIsDown() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		int pgPort = pg.getAddress().getPort();
		pg.stop(0);
		HttpResponse<String> response;
		long elapsedMillis;
		try {
			long start = System.nanoTime();
			response = charge(token, UUID.randomUUID().toString(), """
				{"amount":10000}""");
			elapsedMillis = (System.nanoTime() - start) / 1_000_000;
		}
		finally {
			pg = startPg(pgPort);
		}

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"PENDING\"");
		assertThat(balanceOf(memberId)).isZero();
		// 재시도 간격 100ms를 두 번 기다렸다면 200ms 이상 걸린다. 다시 보내지 않았다면 몇 ms다.
		assertThat(elapsedMillis).isGreaterThanOrEqualTo(200);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	@DisplayName("가짜 PG가 409를 주면 PENDING이고 받은 요청이 1건이며 ERROR 로그를 남긴다")
	void leavesPendingAndLogsErrorOnClientError(CapturedOutput output) throws Exception {
		long memberId = signUp();
		pgHandler = (exchange, body) -> respond(exchange, 409, "{}");

		HttpResponse<String> response = charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"PENDING\"");
		assertThat(pgRequests).hasSize(1);
		assertThat(output.getOut().lines().filter((line) -> line.contains("PG가 승인 요청을 4xx로 거부했다")))
			.singleElement()
			.asString()
			.contains("ERROR");
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("대기인 충전을 같은 멱등 키로 다시 요청하면 PENDING 그대로이고 PG를 다시 부르지 않는다")
	void returnsPendingChargeWithoutCallingPgAgain() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		String key = UUID.randomUUID().toString();
		pgHandler = (exchange, body) -> respond(exchange, 500, "{}");
		HttpResponse<String> first = charge(token, key, """
			{"amount":10000}""");
		pgHandler = (exchange, body) -> respondPayment(exchange, body, "APPROVED");

		HttpResponse<String> retry = charge(token, key, """
			{"amount":10000}""");

		assertThat(retry.statusCode()).isEqualTo(200);
		assertThat(retry.body()).isEqualTo(first.body()).contains("\"status\":\"PENDING\"");
		assertThat(pgRequests).hasSize(3);
		assertThat(balanceOf(memberId)).isZero();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("충전 조회는 200이고 충전 요청의 응답과 본문이 같다")
	void findsCharge() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		HttpResponse<String> charged = charge(token, UUID.randomUUID().toString(), """
			{"amount":10000}""");

		HttpResponse<String> found = send("GET", "/charges/" + idOf(charged.body()), null, token, null);

		assertThat(found.statusCode()).isEqualTo(200);
		assertThat(found.body()).isEqualTo(charged.body());
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("남의 충전과 없는 충전의 조회는 404이고, 토큰이 없으면 401이다")
	void hidesOthersCharge() throws Exception {
		long memberId = signUp();
		long chargeId = idOf(charge(tokenOf(memberId), UUID.randomUUID().toString(), """
			{"amount":10000}""").body());
		String otherToken = tokenOf(signUp());

		HttpResponse<String> others = send("GET", "/charges/" + chargeId, null, otherToken, null);
		HttpResponse<String> missing = send("GET", "/charges/" + (chargeId + 1000), null, otherToken, null);
		HttpResponse<String> noToken = send("GET", "/charges/" + chargeId, null, null, null);

		assertThat(others.statusCode()).isEqualTo(404);
		assertThat(others.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(missing.statusCode()).isEqualTo(404);
		assertThat(noToken.statusCode()).isEqualTo(401);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T11 PG가 승인했지만 응답이 타임아웃")
	void recoveryCompletesChargeApprovedAfterTimeout() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		pgHandler = (exchange, body) -> {
			sleep(1500);
			respondPayment(exchange, body, "APPROVED");
		};
		HttpResponse<String> response = charge(token, UUID.randomUUID().toString(), """
			{"amount":10000}""");
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"PENDING\"");
		long chargeId = idOf(response.body());
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "APPROVED");
		age(chargeId);

		chargeRecovery.recover();

		assertThat(statusOf(chargeId)).isEqualTo("COMPLETED");
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertThat(jdbc.queryForList("select type, amount, source_id from point_history where member_id = ?",
				memberId))
			.containsExactly(Map.of("type", "CHARGE", "amount", 10_000L, "source_id", chargeId));
		assertThat(pgLookups).containsExactly(String.valueOf(chargeId));
		assertThat(send("GET", "/charges/" + chargeId, null, token, null).body())
			.contains("\"status\":\"COMPLETED\"");

		chargeRecovery.recover();

		assertThat(pgLookups).hasSize(1);
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T12 PG에 요청이 닿지 않음")
	void recoveryFailsChargeThatNeverReachedPg() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		int pgPort = pg.getAddress().getPort();
		pg.stop(0);
		HttpResponse<String> response;
		try {
			response = charge(token, UUID.randomUUID().toString(), """
				{"amount":10000}""");
		}
		finally {
			pg = startPg(pgPort);
		}
		assertThat(response.body()).contains("\"status\":\"PENDING\"");
		long chargeId = idOf(response.body());
		age(chargeId);

		chargeRecovery.recover();

		assertThat(statusOf(chargeId)).isEqualTo("FAILED");
		assertThat(pgLookups).containsExactly(String.valueOf(chargeId));
		assertThat(balanceOf(memberId)).isZero();
		assertThat(historyCountOf(memberId)).isZero();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("조회가 DECLINED면 FAILED이고 잔액이 그대로다")
	void recoveryFailsDeclinedCharge() throws Exception {
		long memberId = signUp();
		long chargeId = agedPendingCharge(tokenOf(memberId), 10_000);
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "DECLINED");

		chargeRecovery.recover();

		assertThat(statusOf(chargeId)).isEqualTo("FAILED");
		assertThat(balanceOf(memberId)).isZero();
		assertThat(historyCountOf(memberId)).isZero();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("만든 지 1분이 안 된 대기와 오래된 COMPLETED, FAILED는 복구 작업의 대상이 아니다")
	void recoverySkipsFreshPendingAndFinishedCharges() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		long fresh = pendingCharge(token, 10_000);
		long completed = idOf(charge(token, UUID.randomUUID().toString(), """
			{"amount":10000}""").body());
		pgHandler = (exchange, body) -> respondPayment(exchange, body, "DECLINED");
		long failed = idOf(charge(token, UUID.randomUUID().toString(), """
			{"amount":10000}""").body());
		age(completed);
		age(failed);

		chargeRecovery.recover();

		assertThat(pgLookups).isEmpty();
		assertThat(statusOf(fresh)).isEqualTo("PENDING");
		assertThat(statusOf(completed)).isEqualTo("COMPLETED");
		assertThat(statusOf(failed)).isEqualTo("FAILED");
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("조회가 500이면 PENDING이고 다시 묻지 않는다. 다음 바퀴에 승인이면 COMPLETED다")
	void recoveryLeavesPendingOnServerErrorAndRetriesNextRound() throws Exception {
		long memberId = signUp();
		long chargeId = agedPendingCharge(tokenOf(memberId), 10_000);
		pgLookupHandler = (exchange, orderId) -> respond(exchange, 500, "{}");

		chargeRecovery.recover();

		assertThat(statusOf(chargeId)).isEqualTo("PENDING");
		assertThat(pgLookups).hasSize(1);
		assertThat(balanceOf(memberId)).isZero();

		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "APPROVED");
		chargeRecovery.recover();

		assertThat(statusOf(chargeId)).isEqualTo("COMPLETED");
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("조회가 응답 타임아웃의 두 배 넘게 늦으면 PENDING 그대로다")
	void recoveryLeavesPendingOnLookupTimeout() throws Exception {
		long memberId = signUp();
		long chargeId = agedPendingCharge(tokenOf(memberId), 10_000);
		pgLookupHandler = (exchange, orderId) -> {
			sleep(1500);
			respondLookup(exchange, orderId, 10_000, "APPROVED");
		};

		chargeRecovery.recover();

		assertThat(statusOf(chargeId)).isEqualTo("PENDING");
		assertThat(balanceOf(memberId)).isZero();
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("대기 둘 중 첫째의 조회가 500이고 둘째가 승인이면 첫째는 PENDING, 둘째는 COMPLETED다")
	void recoveryOfOneChargeDoesNotBlockOthers() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		long first = agedPendingCharge(token, 10_000);
		long second = agedPendingCharge(token, 3_000);
		pgLookupHandler = (exchange, orderId) -> {
			if (orderId.equals(String.valueOf(first))) {
				respond(exchange, 500, "{}");
			}
			else {
				respondLookup(exchange, orderId, 3_000, "APPROVED");
			}
		};

		chargeRecovery.recover();

		assertThat(pgLookups).containsExactly(String.valueOf(first), String.valueOf(second));
		assertThat(statusOf(first)).isEqualTo("PENDING");
		assertThat(statusOf(second)).isEqualTo("COMPLETED");
		assertThat(balanceOf(memberId)).isEqualTo(3_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	@DisplayName("한 건의 결과 반영이 예외로 끝나면 ERROR 로그를 남기고 다음 건을 처리한다")
	void recoveryContinuesAfterExceptionInOneCharge(CapturedOutput output) throws Exception {
		long brokenMemberId = signUp();
		long memberId = signUp();
		long broken = agedPendingCharge(tokenOf(brokenMemberId), 10_000);
		long healthy = agedPendingCharge(tokenOf(memberId), 10_000);
		// 포인트 줄이 없으면 포인트 지급이 예외로 끝난다.
		jdbc.update("delete from member_point where member_id = ?", brokenMemberId);
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "APPROVED");

		chargeRecovery.recover();

		assertThat(statusOf(broken)).isEqualTo("PENDING");
		assertThat(statusOf(healthy)).isEqualTo("COMPLETED");
		assertThat(output.getOut().lines().filter((line) -> line.contains("복구 작업이 충전을 처리하지 못했다")))
			.singleElement()
			.asString()
			.contains("ERROR", "chargeId=" + broken);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	@DisplayName("조회가 승인인데 금액이 충전과 다르면 PENDING 그대로이고 ERROR 로그를 남긴다")
	void recoveryLeavesPendingWhenAmountDiffers(CapturedOutput output) throws Exception {
		long memberId = signUp();
		long chargeId = agedPendingCharge(tokenOf(memberId), 10_000);
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 20_000, "APPROVED");

		chargeRecovery.recover();

		assertThat(statusOf(chargeId)).isEqualTo("PENDING");
		assertThat(balanceOf(memberId)).isZero();
		assertThat(output.getOut().lines().filter((line) -> line.contains("PG 결제의 금액이 충전과 다르다")))
			.singleElement()
			.asString()
			.contains("ERROR");
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("대기가 101건이면 한 바퀴에 오래된 100건을 처리하고, 다음 바퀴에 가장 새것 1건을 처리한다")
	void recoveryProcessesAtMost100PerRound() throws Exception {
		long memberId = signUp();
		// 시간대와 상관없이 1분이 지난 시각이 되도록 아주 옛날로 넣는다. 뒤의 줄일수록 새것이다.
		jdbc.batchUpdate("""
				insert into charge (member_id, amount, status, idempotency_key, created_at)
				values (?, 1000, 'PENDING', ?, timestamp('2000-01-01') + interval ? second)""",
				IntStream.range(0, 101)
					.mapToObj((i) -> new Object[] { memberId, "recovery-" + i, i })
					.toList());
		long newest = jdbc.queryForObject("select max(id) from charge where member_id = ?", Long.class, memberId);

		chargeRecovery.recover();

		assertThat(pgLookups).hasSize(100).doesNotContain(String.valueOf(newest));
		assertThat(jdbc.queryForList("select id from charge where member_id = ? and status = 'PENDING'",
				Long.class, memberId))
			.containsExactly(newest);

		chargeRecovery.recover();

		assertThat(pgLookups).hasSize(101).endsWith(String.valueOf(newest));
		assertThat(statusOf(newest)).isEqualTo("FAILED");
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T14 요청 처리와 복구 작업이 같은 충전을 동시에 완료하려 함(차례가 정해진 판)")
	void requestAppliesAfterRecoveryCompletedSameCharge() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		CountDownLatch received = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		pgHandler = (exchange, body) -> {
			received.countDown();
			try {
				release.await();
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			respondPayment(exchange, body, "APPROVED");
		};
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "APPROVED");

		HttpResponse<String> response;
		long heldMillis;
		try (var executor = Executors.newSingleThreadExecutor()) {
			Future<HttpResponse<String>> request = executor.submit(() -> charge(token, UUID.randomUUID().toString(), """
				{"amount":10000}"""));
			assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
			long start = System.nanoTime();
			try {
				long chargeId = Long.parseLong(orderIdOf(pgRequests.get(0)));
				age(chargeId);
				chargeRecovery.recover();
				assertThat(statusOf(chargeId)).isEqualTo("COMPLETED");
			}
			finally {
				release.countDown();
				heldMillis = (System.nanoTime() - start) / 1_000_000;
			}
			response = request.get();
		}

		// 응답 타임아웃(500ms) 안에 풀었으니 요청 쪽도 승인을 받아 결과 반영을 불렀다. 타임아웃이었다면 PENDING이다.
		assertThat(heldMillis).isLessThan(500);
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"COMPLETED\"");
		assertThat(historyCountOf(memberId)).isOne();
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	@DisplayName("T14 요청 처리와 복구 작업이 같은 충전을 동시에 완료하려 함(동시 판)")
	void concurrentRecoveriesCompleteChargeOnce(CapturedOutput output) throws Exception {
		long memberId = signUp();
		long chargeId = agedPendingCharge(tokenOf(memberId), 10_000);
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "APPROVED");

		try (var executor = Executors.newFixedThreadPool(10)) {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<?>> futures = new ArrayList<>();
			for (int i = 0; i < 10; i++) {
				futures.add(executor.submit(() -> {
					start.await();
					chargeRecovery.recover();
					return null;
				}));
			}
			start.countDown();
			for (Future<?> future : futures) {
				future.get();
			}
		}

		assertThat(statusOf(chargeId)).isEqualTo("COMPLETED");
		assertThat(historyCountOf(memberId)).isOne();
		assertThat(balanceOf(memberId)).isEqualTo(10_000);
		// recover()는 한 건의 예외를 로그로 삼킨다. 그래서 예외로 끝난 것이 없다는 것은 이 로그가 없다는 것까지 본다.
		assertThat(output.getOut()).doesNotContain("복구 작업이 충전을 처리하지 못했다");
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("같은 회원의 충전 완료가 요청 처리와 복구 작업에서 동시에 일어남")
	void chargesCompletedByRequestsAndRecoveryAtOnceAllCount() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		for (int i = 0; i < 5; i++) {
			agedPendingCharge(token, 10_000);
		}
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "APPROVED");

		List<HttpResponse<String>> responses = new ArrayList<>();
		try (var executor = Executors.newFixedThreadPool(6)) {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<HttpResponse<String>>> requests = new ArrayList<>();
			for (int i = 0; i < 5; i++) {
				requests.add(executor.submit(() -> {
					start.await();
					return charge(token, UUID.randomUUID().toString(), """
						{"amount":10000}""");
				}));
			}
			Future<?> recovery = executor.submit(() -> {
				start.await();
				chargeRecovery.recover();
				return null;
			});
			start.countDown();
			for (Future<HttpResponse<String>> request : requests) {
				responses.add(request.get());
			}
			recovery.get();
		}

		assertThat(responses).extracting(HttpResponse::body).allMatch((body) -> body.contains("\"status\":\"COMPLETED\""));
		assertThat(jdbc.queryForList("select status from charge where member_id = ?", String.class, memberId))
			.hasSize(10)
			.containsOnly("COMPLETED");
		// 포인트 줄의 락이 없으면 두 변경이 같은 잔액을 읽어 한쪽의 증가가 사라진다.
		assertThat(balanceOf(memberId)).isEqualTo(100_000);
		assertThat(historyCountOf(memberId)).isEqualTo(10);
		assertThat(jdbc.queryForObject("select max(balance_after) from point_history where member_id = ?", Long.class,
				memberId))
			.isEqualTo(balanceOf(memberId));
		assertBalanceMatchesHistories(memberId);
	}

	@Test
	@DisplayName("T15 같은 회원의 충전 완료와 구매가 동시에 일어남")
	void chargesCompletedByRecoveryAndPurchasesAtOnceAllCount() throws Exception {
		long readerId = signUp();
		String readerToken = tokenOf(readerId);
		// 시작 잔액이 있어서 구매가 충전보다 먼저 처리돼도 잔액 부족이 나지 않는다.
		charge(readerToken, UUID.randomUUID().toString(), """
			{"amount":10000}""");
		for (int i = 0; i < 5; i++) {
			agedPendingCharge(readerToken, 10_000);
		}
		pgLookupHandler = (exchange, orderId) -> respondLookup(exchange, orderId, 10_000, "APPROVED");
		String creatorToken = tokenOf(signUp());
		send("POST", "/channels", """
			{"name":"내 채널"}""", creatorToken, null);
		List<Long> postIds = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			postIds.add(idOf(send("POST", "/posts", """
				{"title":"유료 글","body":"본문","price":1000}""", creatorToken, null).body()));
		}

		List<Integer> statuses = new ArrayList<>();
		try (var executor = Executors.newFixedThreadPool(11)) {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<Integer>> purchases = new ArrayList<>();
			for (long postId : postIds) {
				purchases.add(executor.submit(() -> {
					start.await();
					return send("POST", "/posts/" + postId + "/purchase", null, readerToken, null).statusCode();
				}));
			}
			Future<?> recovery = executor.submit(() -> {
				start.await();
				chargeRecovery.recover();
				return null;
			});
			start.countDown();
			for (Future<Integer> purchase : purchases) {
				statuses.add(purchase.get());
			}
			recovery.get();
		}

		assertThat(jdbc.queryForList("select status from charge where member_id = ?", String.class, readerId))
			.hasSize(6)
			.containsOnly("COMPLETED");
		assertThat(statuses).hasSize(10).containsOnly(200);
		// 충전 완료와 구매가 같은 포인트 줄을 잠근다. 락이 없으면 두 변경이 같은 잔액을 읽어 한쪽이 사라진다.
		assertThat(balanceOf(readerId)).isEqualTo(50_000);
		assertThat(historyCountOf(readerId)).isEqualTo(16);
		assertThat(jdbc.queryForObject(
				"select balance_after from point_history where member_id = ? order by id desc limit 1", Long.class,
				readerId))
			.isEqualTo(balanceOf(readerId));
		assertBalanceMatchesHistories(readerId);
	}

	@Test
	@DisplayName("테스트 컨텍스트에서는 스케줄이 꺼져 있다")
	void schedulingIsDisabledInTests() {
		assertThat(context.getBeanNamesForType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
	}

	// 결정 기록 0003의 실험. 버린 대안 "저장, PG 호출, 포인트 지급을 한 트랜잭션에"를 지금 구현과 같은 가짜 PG로 잰다.
	// 잰 값은 출력해서 결정 기록에 옮긴다.
	@Nested
	@DisplayName("결정 기록 0003의 실험")
	class OneTransactionExperiment {

		@Autowired
		ChargeService chargeService;

		@Autowired
		ChargeRecorder recorder;

		@Autowired
		PgClient pgClient;

		@Autowired
		TransactionTemplate transactionTemplate;

		@Autowired
		DataSource dataSource;

		@Test
		@DisplayName("실험 1, 2 한 트랜잭션: PG가 10건을 붙잡은 동안 커넥션 10개가 다 잡히고, 상관없는 GET /points가 PG가 풀릴 때까지 기다린다")
		void oneTransactionHoldsConnectionsWhileWaitingForPg() throws Exception {
			Measurement measurement = chargeTenWhilePgHolds(
					(memberId, key) -> chargeInOneTransaction(memberId, key, () -> {
					}));

			System.out.println("실험 1, 2 [한 트랜잭션] " + measurement);
			assertThat(measurement.activeConnections()).isEqualTo(10);
			assertThat(measurement.pointsMillis()).isGreaterThanOrEqualTo(300);
		}

		@Test
		@DisplayName("실험 1, 2 지금 구현: PG가 10건을 붙잡은 동안 잡힌 커넥션이 없고, 상관없는 GET /points가 바로 끝난다")
		void currentHoldsNoConnectionWhileWaitingForPg() throws Exception {
			Measurement measurement = chargeTenWhilePgHolds(
					(memberId, key) -> chargeService.charge(memberId, 10_000, key));

			System.out.println("실험 1, 2 [지금 구현] " + measurement);
			assertThat(measurement.activeConnections()).isZero();
			assertThat(measurement.pointsMillis()).isLessThan(200);
		}

		@Test
		@DisplayName("실험 3 한 트랜잭션: PG 승인 직후 예외로 끝나면 충전 줄이 없고 가짜 PG에는 승인 1건이 남는다")
		void oneTransactionLeavesNoTraceOfApprovedPayment() throws Exception {
			long memberId = signUp();

			assertThatThrownBy(() -> chargeInOneTransaction(memberId, UUID.randomUUID().toString(), () -> {
				throw new IllegalStateException("승인 응답을 받은 직후의 예외");
			})).isInstanceOf(IllegalStateException.class);

			long chargeRows = chargeCountOf(memberId);
			System.out.println("실험 3 [한 트랜잭션] 충전 줄=" + chargeRows + ", 가짜 PG가 승인한 요청=" + pgRequests.size());
			assertThat(chargeRows).isZero();
			assertThat(pgRequests).hasSize(1);
			// 가짜 PG가 승인한 주문번호의 충전이 DB에 없다. 복구 작업이 물어볼 대기 줄도 없다.
			assertThat(jdbc.queryForObject("select count(*) from charge where id = ?", Long.class,
					Long.parseLong(orderIdOf(pgRequests.get(0)))))
				.isZero();
			assertThat(balanceOf(memberId)).isZero();
			assertBalanceMatchesHistories(memberId);
		}

		// 버린 대안. 바깥 트랜잭션 하나에 안쪽의 @Transactional(create, apply)이 합류한다.
		private Charge chargeInOneTransaction(long memberId, String idempotencyKey, Runnable afterApproval) {
			return transactionTemplate.execute((status) -> {
				Charge charge = recorder.create(memberId, 10_000, idempotencyKey);
				Optional<PaymentStatus> result = pgClient.approve(charge.getId(), 10_000);
				afterApproval.run();
				return result.map((approved) -> recorder.apply(charge.getId(), approved == PaymentStatus.APPROVED))
					.orElse(charge);
			});
		}

		// 회원 10명이 10,000씩 동시에 충전하고, 가짜 PG가 10건을 다 받으면 사용 중 커넥션 수를 읽는다.
		// 그 순간 다른 회원의 GET /points를 보내고 300ms 뒤에 가짜 PG를 풀어 준다.
		// 커넥션이 다 잡혀 있을 수 있으니 붙잡은 동안 테스트 스레드는 DB를 읽지 않는다.
		private Measurement chargeTenWhilePgHolds(BiFunction<Long, String, Charge> charger) throws Exception {
			List<Long> memberIds = new ArrayList<>();
			for (int i = 0; i < 10; i++) {
				memberIds.add(signUp());
			}
			String bystanderToken = tokenOf(signUp());
			HikariPoolMXBean pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
			AtomicLong firstReceivedAt = new AtomicLong();
			CountDownLatch received = new CountDownLatch(10);
			CountDownLatch release = new CountDownLatch(1);
			pgHandler = (exchange, body) -> {
				firstReceivedAt.compareAndSet(0, System.nanoTime());
				received.countDown();
				try {
					release.await();
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				respondPayment(exchange, body, "APPROVED");
			};

			Measurement measurement;
			try (var executor = Executors.newFixedThreadPool(11)) {
				List<Future<Charge>> charges = memberIds.stream()
					.map((memberId) -> executor.submit(() -> charger.apply(memberId, UUID.randomUUID().toString())))
					.toList();
				int activeConnections;
				Future<Long> pointsMillis;
				long heldMillis;
				try {
					assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
					activeConnections = pool.getActiveConnections();
					pointsMillis = executor.submit(() -> {
						long start = System.nanoTime();
						assertThat(send("GET", "/points", null, bystanderToken, null).statusCode()).isEqualTo(200);
						return (System.nanoTime() - start) / 1_000_000;
					});
					sleep(300);
				}
				finally {
					release.countDown();
					heldMillis = (System.nanoTime() - firstReceivedAt.get()) / 1_000_000;
				}
				for (Future<Charge> charge : charges) {
					assertThat(charge.get().getStatus()).isEqualTo(ChargeStatus.COMPLETED);
				}
				measurement = new Measurement(activeConnections, pointsMillis.get(), heldMillis);
			}
			// 응답 타임아웃(500ms) 안에 풀었다. 그래서 10건이 다 승인을 받아 완료됐다.
			assertThat(measurement.heldMillis()).isLessThan(500);
			for (long memberId : memberIds) {
				assertThat(balanceOf(memberId)).isEqualTo(10_000);
				assertBalanceMatchesHistories(memberId);
			}
			return measurement;
		}

		record Measurement(int activeConnections, long pointsMillis, long heldMillis) {
		}

	}

	// 승인 요청이 500만 받아 대기로 남은 충전을 만들고, 만든 지 1분이 지난 것으로 만든다.
	private long agedPendingCharge(String token, long amount) throws Exception {
		long chargeId = pendingCharge(token, amount);
		age(chargeId);
		return chargeId;
	}

	private long pendingCharge(String token, long amount) throws Exception {
		PgHandler previous = pgHandler;
		pgHandler = (exchange, body) -> respond(exchange, 500, "{}");
		try {
			HttpResponse<String> response = charge(token, UUID.randomUUID().toString(), """
				{"amount":%d}""".formatted(amount));
			assertThat(response.body()).contains("\"status\":\"PENDING\"");
			return idOf(response.body());
		}
		finally {
			pgHandler = previous;
		}
	}

	// 그 충전을 만든 지 1분이 지난 것으로 만든다.
	private void age(long chargeId) {
		jdbc.update("update charge set created_at = created_at - interval 2 minute where id = ?", chargeId);
	}

	private String statusOf(long chargeId) {
		return jdbc.queryForObject("select status from charge where id = ?", String.class, chargeId);
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private long chargeCountOf(long memberId) {
		return jdbc.queryForObject("select count(*) from charge where member_id = ?", Long.class, memberId);
	}

	private long historyCountOf(long memberId) {
		return jdbc.queryForObject("select count(*) from point_history where member_id = ?", Long.class, memberId);
	}

	private void assertBalanceMatchesHistories(long memberId) {
		long balance = balanceOf(memberId);
		long sum = jdbc.queryForObject("select coalesce(sum(amount), 0) from point_history where member_id = ?",
				Long.class, memberId);
		assertThat(balance).isEqualTo(sum).isNotNegative();
	}

	private long balanceOf(long memberId) {
		return jdbc.queryForObject("select balance from member_point where member_id = ?", Long.class, memberId);
	}

	private static HttpServer startPg(int port) {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("localhost", port), 0);
			server.createContext("/pg/payments", exchange -> {
				if (exchange.getRequestMethod().equals("GET")) {
					String orderId = exchange.getRequestURI().getPath().substring("/pg/payments/".length());
					pgLookups.add(orderId);
					pgLookupHandler.handle(exchange, orderId);
					return;
				}
				String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				pgRequests.add(body);
				pgHandler.handle(exchange, body);
			});
			// 기본은 스레드 하나라서 늦게 응답하는 핸들러가 다른 요청을 막는다.
			server.setExecutor(Executors.newCachedThreadPool());
			server.start();
			return server;
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	// 모의 PG의 승인 응답과 같은 모양이다.
	private static void respondPayment(HttpExchange exchange, String body, String status) throws IOException {
		String approvedAt = status.equals("APPROVED") ? "\"" + Instant.now() + "\"" : "null";
		respond(exchange, 200, """
			{"orderId":"%s","amount":%s,"status":"%s","approvedAt":%s}""".formatted(orderIdOf(body),
				body.replaceFirst("^.*\"amount\":(\\d+).*$", "$1"), status, approvedAt));
	}

	// 모의 PG의 조회 응답과 같은 모양이다.
	private static void respondLookup(HttpExchange exchange, String orderId, long amount, String status)
			throws IOException {
		String approvedAt = status.equals("APPROVED") ? "\"" + Instant.now() + "\"" : "null";
		respond(exchange, 200, """
			{"orderId":"%s","amount":%d,"status":"%s","approvedAt":%s}""".formatted(orderId, amount, status,
				approvedAt));
	}

	private static void respond(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		try (var out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}

	private static String orderIdOf(String pgRequestBody) {
		return pgRequestBody.replaceFirst("^.*\"orderId\":\"([^\"]+)\".*$", "$1");
	}

	private static long idOf(String body) {
		return Long.parseLong(body.replaceFirst("^\\{\"id\":(\\d+),.*$", "$1"));
	}

	private String tokenOf(long memberId) {
		return accessTokenIssuer.issue(memberId, Instant.now());
	}

	private long signUp() throws Exception {
		String email = UUID.randomUUID() + "@example.com";
		send("POST", "/members", """
			{"email":"%s","password":"password1","nickname":"독자"}""".formatted(email), null, null);
		return jdbc.queryForObject("select id from member where email = ?", Long.class, email);
	}

	private HttpResponse<String> charge(String token, String idempotencyKey, String body) throws Exception {
		return send("POST", "/charges", body, token, idempotencyKey);
	}

	private HttpResponse<String> send(String method, String path, String body, String token, String idempotencyKey)
			throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		if (body != null) {
			request.header("Content-Type", "application/json");
		}
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		if (idempotencyKey != null) {
			request.header("Idempotency-Key", idempotencyKey);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

}
