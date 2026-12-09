package com.geulgap.mock.behavior;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class BehaviorTests {

	static final String ALL_ZERO = """
		{"pg":{"delayMs":0,"errorRate":0.0,"declineRate":0.0},"sender":{"delayMs":0,"errorRate":0.0}}""";

	@Value("${local.server.port}")
	int port;

	HttpClient client = HttpClient.newHttpClient();

	@BeforeEach
	void resetBehavior() throws Exception {
		assertThat(behave("{}").statusCode()).isEqualTo(200);
	}

	@Test
	@DisplayName("동작 설정에 빈 본문 {}를 보내면 200과 다섯 값이 전부 0인 설정을 준다")
	void resetsToZero() throws Exception {
		HttpResponse<String> response = behave("{}");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(ALL_ZERO);
	}

	@Test
	@DisplayName("동작 설정은 전체 교체라서 일부만 보내면 빠진 칸이 앞서 켠 값 대신 0이 된다")
	void replacesWholeBehavior() throws Exception {
		assertThat(behave("""
			{"sender":{"errorRate":1}}""").body()).isEqualTo("""
			{"pg":{"delayMs":0,"errorRate":0.0,"declineRate":0.0},"sender":{"delayMs":0,"errorRate":1.0}}""");

		HttpResponse<String> response = behave("""
			{"pg":{"delayMs":100}}""");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo("""
			{"pg":{"delayMs":100,"errorRate":0.0,"declineRate":0.0},"sender":{"delayMs":0,"errorRate":0.0}}""");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"{\"pg\":{\"errorRate\":-0.1}}",
			"{\"pg\":{\"errorRate\":1.1}}",
			"{\"pg\":{\"declineRate\":-0.1}}",
			"{\"pg\":{\"declineRate\":1.1}}",
			"{\"pg\":{\"delayMs\":-1}}",
			"{\"sender\":{\"errorRate\":-0.1}}",
			"{\"sender\":{\"errorRate\":1.1}}",
			"{\"sender\":{\"delayMs\":-1}}"})
	@DisplayName("비율이 0.0~1.0을 벗어나거나 지연이 음수면 400이고, 승인 요청이 앞의 정상 설정대로 동작한다")
	void rejectsOutOfRangeBehavior(String body) throws Exception {
		behave("""
			{"pg":{"declineRate":1}}""");

		assertThat(behave(body).statusCode()).isEqualTo(400);
		assertThat(approve(UUID.randomUUID().toString()).body()).contains("\"status\":\"DECLINED\"");
	}

	@Test
	@DisplayName("pg.declineRate가 1이면 새 주문번호의 승인 요청이 200 DECLINED이고, 설정을 초기화한 뒤 다시 보내도 DECLINED다")
	void declinesAndKeepsDecision() throws Exception {
		behave("""
			{"pg":{"declineRate":1}}""");
		String orderId = UUID.randomUUID().toString();

		HttpResponse<String> declined = approve(orderId);

		assertThat(declined.statusCode()).isEqualTo(200);
		assertThat(declined.body()).isEqualTo("""
			{"orderId":"%s","amount":10000,"status":"DECLINED","approvedAt":null}""".formatted(orderId));
		assertThat(find(orderId).body()).isEqualTo(declined.body());
		behave("{}");
		assertThat(approve(orderId).body()).isEqualTo(declined.body());
	}

	@Test
	@DisplayName("pg.errorRate가 1이면 승인 요청이 500이고 조회가 404이며, 설정을 초기화한 뒤 다시 보내면 APPROVED다")
	void failsWithoutRecording() throws Exception {
		behave("""
			{"pg":{"errorRate":1}}""");
		String orderId = UUID.randomUUID().toString();

		assertThat(approve(orderId).statusCode()).isEqualTo(500);
		assertThat(find(orderId).statusCode()).isEqualTo(404);
		behave("{}");
		HttpResponse<String> retried = approve(orderId);
		assertThat(retried.statusCode()).isEqualTo(200);
		assertThat(retried.body()).contains("\"status\":\"APPROVED\"");
	}

	@Test
	@DisplayName("pg.errorRate와 pg.declineRate가 둘 다 1이면 오류가 먼저라 500이고 조회가 404다")
	void errorWinsOverDecline() throws Exception {
		behave("""
			{"pg":{"errorRate":1,"declineRate":1}}""");
		String orderId = UUID.randomUUID().toString();

		assertThat(approve(orderId).statusCode()).isEqualTo(500);
		assertThat(find(orderId).statusCode()).isEqualTo(404);
	}

	@Test
	@DisplayName("이미 승인된 주문번호에 pg.errorRate 1로 다시 요청하면 500이고, 결제는 APPROVED 그대로다")
	void errorKeepsExistingPayment() throws Exception {
		String orderId = UUID.randomUUID().toString();
		HttpResponse<String> approved = approve(orderId);
		behave("""
			{"pg":{"errorRate":1}}""");

		assertThat(approve(orderId).statusCode()).isEqualTo(500);
		assertThat(find(orderId).body()).isEqualTo(approved.body()).contains("\"status\":\"APPROVED\"");
	}

	@Test
	@DisplayName("pg.delayMs가 1000이면 승인 응답이 1초 이상 걸리고, 응답이 오기 전에 조회하면 이미 APPROVED다")
	void recordsBeforeDelayedResponse() throws Exception {
		behave("""
			{"pg":{"delayMs":1000}}""");
		String orderId = UUID.randomUUID().toString();
		long start = System.nanoTime();

		CompletableFuture<HttpResponse<String>> approving = client.sendAsync(approveRequest(orderId),
				HttpResponse.BodyHandlers.ofString());
		HttpResponse<String> found = find(orderId);
		while (found.statusCode() == 404 && !approving.isDone()) {
			Thread.sleep(20);
			found = find(orderId);
		}

		assertThat(approving).isNotDone();
		assertThat(found.statusCode()).isEqualTo(200);
		assertThat(found.body()).contains("\"status\":\"APPROVED\"");
		HttpResponse<String> approved = approving.join();
		assertThat(elapsedMs(start)).isGreaterThanOrEqualTo(1000);
		assertThat(approved.body()).isEqualTo(found.body());
	}

	@Test
	@DisplayName("pg.delayMs가 1000이면 거절과 같은 주문번호의 재요청도 1초 이상 걸린다")
	void delaysDeclineAndRepeat() throws Exception {
		behave("""
			{"pg":{"delayMs":1000,"declineRate":1}}""");
		String orderId = UUID.randomUUID().toString();

		long start = System.nanoTime();
		assertThat(approve(orderId).body()).contains("\"status\":\"DECLINED\"");
		assertThat(elapsedMs(start)).isGreaterThanOrEqualTo(1000);

		start = System.nanoTime();
		assertThat(approve(orderId).statusCode()).isEqualTo(200);
		assertThat(elapsedMs(start)).isGreaterThanOrEqualTo(1000);
	}

	@Test
	@DisplayName("pg.delayMs가 1000이어도 400과 409는 500ms 안에 온다")
	void doesNotDelayRejections() throws Exception {
		String orderId = UUID.randomUUID().toString();
		approve(orderId);
		behave("""
			{"pg":{"delayMs":1000}}""");

		long start = System.nanoTime();
		assertThat(send(post("/pg/payments", "{\"orderId\":\"\",\"amount\":10000}")).statusCode()).isEqualTo(400);
		assertThat(elapsedMs(start)).isLessThan(500);

		start = System.nanoTime();
		assertThat(send(post("/pg/payments", "{\"orderId\":\"" + orderId + "\",\"amount\":20000}")).statusCode())
			.isEqualTo(409);
		assertThat(elapsedMs(start)).isLessThan(500);
	}

	@Test
	@DisplayName("pg.errorRate 1, pg.delayMs 1000이면 승인 요청의 500과 조회가 500ms 안에 온다")
	void doesNotDelayErrorAndFind() throws Exception {
		String orderId = UUID.randomUUID().toString();
		approve(orderId);
		behave("""
			{"pg":{"errorRate":1,"delayMs":1000}}""");

		long start = System.nanoTime();
		assertThat(approve(orderId).statusCode()).isEqualTo(500);
		assertThat(elapsedMs(start)).isLessThan(500);

		start = System.nanoTime();
		assertThat(find(orderId).statusCode()).isEqualTo(200);
		assertThat(elapsedMs(start)).isLessThan(500);
	}

	private long elapsedMs(long startNanos) {
		return (System.nanoTime() - startNanos) / 1_000_000;
	}

	private HttpResponse<String> approve(String orderId) throws Exception {
		return send(approveRequest(orderId));
	}

	private HttpRequest approveRequest(String orderId) {
		return post("/pg/payments", """
			{"orderId":"%s","amount":10000}""".formatted(orderId));
	}

	private HttpResponse<String> find(String orderId) throws Exception {
		return send(HttpRequest.newBuilder(uri("/pg/payments/" + orderId)).GET().build());
	}

	private HttpResponse<String> behave(String body) throws Exception {
		return send(HttpRequest.newBuilder(uri("/behavior"))
			.header("Content-Type", "application/json")
			.PUT(HttpRequest.BodyPublishers.ofString(body))
			.build());
	}

	private HttpRequest post(String path, String body) {
		return HttpRequest.newBuilder(uri(path))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

}
