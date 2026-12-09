package com.geulgap.mock.pg;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class PaymentTests {

	@Value("${local.server.port}")
	int port;

	HttpClient client = HttpClient.newHttpClient();

	@BeforeEach
	void resetBehavior() throws Exception {
		HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri("/behavior"))
			.header("Content-Type", "application/json")
			.PUT(HttpRequest.BodyPublishers.ofString("{}"))
			.build(), HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).isEqualTo(200);
	}

	@Test
	@DisplayName("새 주문번호로 승인을 요청하면 200과 APPROVED 결제를 주고, 조회가 같은 본문을 준다")
	void approvesNewPayment() throws Exception {
		String orderId = UUID.randomUUID().toString();

		HttpResponse<String> approved = approve(orderId, 10000);

		assertThat(approved.statusCode()).isEqualTo(200);
		assertThat(approved.body())
			.matches("\\{\"orderId\":\"" + orderId + "\",\"amount\":10000,\"status\":\"APPROVED\",\"approvedAt\":\"\\d{4}-\\d{2}-\\d{2}T[^\"]+Z\"}");
		HttpResponse<String> found = find(orderId);
		assertThat(found.statusCode()).isEqualTo(200);
		assertThat(found.body()).isEqualTo(approved.body());
	}

	@Test
	@DisplayName("같은 주문번호와 같은 금액으로 승인을 두 번 요청하면 두 응답의 본문이 approvedAt까지 같다")
	void returnsSamePaymentForRepeatedApproval() throws Exception {
		String orderId = UUID.randomUUID().toString();

		HttpResponse<String> first = approve(orderId, 10000);
		HttpResponse<String> second = approve(orderId, 10000);

		assertThat(second.statusCode()).isEqualTo(200);
		assertThat(second.body()).isEqualTo(first.body());
	}

	@Test
	@DisplayName("같은 주문번호의 승인 요청 10개가 동시에 오면 10개 모두 200이고 본문이 전부 같다")
	void approvesOnceUnderConcurrentRequests() throws Exception {
		String orderId = UUID.randomUUID().toString();

		List<HttpResponse<String>> responses = IntStream.range(0, 10)
			.mapToObj(i -> client.sendAsync(post("/pg/payments", body(orderId, 10000)), HttpResponse.BodyHandlers.ofString()))
			.toList()
			.stream()
			.map(CompletableFuture::join)
			.toList();

		assertThat(responses).allSatisfy(response -> assertThat(response.statusCode()).isEqualTo(200));
		assertThat(responses.stream().map(HttpResponse::body).distinct()).hasSize(1);
	}

	@Test
	@DisplayName("같은 주문번호를 다른 금액으로 보내면 409이고, 조회하면 첫 금액 그대로다")
	void rejectsDifferentAmountForSameOrderId() throws Exception {
		String orderId = UUID.randomUUID().toString();
		HttpResponse<String> first = approve(orderId, 10000);

		HttpResponse<String> conflict = approve(orderId, 20000);

		assertThat(conflict.statusCode()).isEqualTo(409);
		assertThat(find(orderId).body()).isEqualTo(first.body());
	}

	@Test
	@DisplayName("없는 주문번호를 조회하면 404다")
	void returnsNotFoundForUnknownOrderId() throws Exception {
		assertThat(find(UUID.randomUUID().toString()).statusCode()).isEqualTo(404);
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"{\"amount\":10000}",
			"{\"orderId\":\"\",\"amount\":10000}",
			"{\"orderId\":\"   \",\"amount\":10000}"})
	@DisplayName("주문번호가 없거나 비었거나 공백뿐이면 400이다")
	void rejectsBlankOrderId(String body) throws Exception {
		assertThat(client.send(post("/pg/payments", body), HttpResponse.BodyHandlers.ofString()).statusCode())
			.isEqualTo(400);
	}

	@ParameterizedTest
	@ValueSource(strings = {"", ",\"amount\":0", ",\"amount\":-1"})
	@DisplayName("금액이 없거나 0 이하면 400이고, 그 주문번호를 조회하면 404다")
	void rejectsNonPositiveAmount(String amountField) throws Exception {
		String orderId = UUID.randomUUID().toString();

		HttpResponse<String> response = client.send(
				post("/pg/payments", "{\"orderId\":\"" + orderId + "\"" + amountField + "}"),
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(find(orderId).statusCode()).isEqualTo(404);
	}

	private HttpResponse<String> approve(String orderId, long amount) throws Exception {
		return client.send(post("/pg/payments", body(orderId, amount)), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> find(String orderId) throws Exception {
		return client.send(HttpRequest.newBuilder(uri("/pg/payments/" + orderId)).GET().build(),
				HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest post(String path, String body) {
		return HttpRequest.newBuilder(uri(path))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
	}

	private String body(String orderId, long amount) {
		return """
			{"orderId":"%s","amount":%d}""".formatted(orderId, amount);
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

}
