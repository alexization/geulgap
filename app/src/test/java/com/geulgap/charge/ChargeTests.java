package com.geulgap.charge;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.geulgap.TestcontainersConfiguration;
import com.geulgap.auth.AccessTokenIssuer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

@Import(TestcontainersConfiguration.class)
// 응답 타임아웃 테스트가 3초씩 기다리지 않게 줄인다.
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "spring.http.clients.read-timeout=500ms")
class ChargeTests {

	// 가짜 PG. 받은 요청의 본문을 기록하고, 응답은 테스트마다 갈아 끼운 핸들러가 정한다.
	interface PgHandler {

		void handle(HttpExchange exchange, String body) throws IOException;

	}

	static final List<String> pgRequests = new CopyOnWriteArrayList<>();

	static volatile PgHandler pgHandler;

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

	@Value("${local.server.port}")
	int port;

	@BeforeEach
	void resetPg() {
		pgRequests.clear();
		pgHandler = (exchange, body) -> respondPayment(exchange, body, "APPROVED");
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
