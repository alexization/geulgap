package com.geulgap.mock.sender;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class NotificationTests {

	@Value("${local.server.port}")
	int port;

	HttpClient client = HttpClient.newHttpClient();

	@BeforeEach
	void resetBehavior() throws Exception {
		assertThat(behave("{}").statusCode()).isEqualTo(200);
	}

	@Test
	@DisplayName("발송을 요청하면 200이고 본문이 없으며, 받는 회원 id와 내용이 로그 한 줄로 남는다")
	void sendsAndLogs(CapturedOutput output) throws Exception {
		String message = UUID.randomUUID().toString();

		HttpResponse<String> response = send(3, message);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEmpty();
		assertThat(output.getOut().lines().filter(line -> line.contains(message)).toList())
			.singleElement()
			.satisfies(line -> assertThat(line).contains("recipientId=3"));
	}

	@Test
	@DisplayName("같은 알림이 두 번 오면 둘 다 200이고 로그도 두 줄 남는다")
	void doesNotDeduplicate(CapturedOutput output) throws Exception {
		String message = UUID.randomUUID().toString();

		assertThat(send(3, message).statusCode()).isEqualTo(200);
		assertThat(send(3, message).statusCode()).isEqualTo(200);

		assertThat(output.getOut().lines().filter(line -> line.contains(message))).hasSize(2);
	}

	@Test
	@DisplayName("sender.errorRate가 1이면 500이고 로그가 남지 않는다")
	void failsWithoutLog(CapturedOutput output) throws Exception {
		behave("""
			{"sender":{"errorRate":1}}""");
		String message = UUID.randomUUID().toString();

		assertThat(send(3, message).statusCode()).isEqualTo(500);
		assertThat(output.getOut()).doesNotContain(message);
	}

	@Test
	@DisplayName("sender.delayMs가 300이면 발송 응답이 300ms 이상 걸린다")
	void delays() throws Exception {
		behave("""
			{"sender":{"delayMs":300}}""");

		long start = System.nanoTime();
		assertThat(send(3, "hello").statusCode()).isEqualTo(200);
		assertThat(elapsedMs(start)).isGreaterThanOrEqualTo(300);
	}

	@Test
	@DisplayName("sender.delayMs가 1000이어도 승인 요청은 500ms 안에 온다")
	void senderDelayDoesNotSlowPg() throws Exception {
		behave("""
			{"sender":{"delayMs":1000}}""");

		long start = System.nanoTime();
		assertThat(send(post("/pg/payments", """
			{"orderId":"%s","amount":10000}""".formatted(UUID.randomUUID()))).statusCode()).isEqualTo(200);
		assertThat(elapsedMs(start)).isLessThan(500);
	}

	@Test
	@DisplayName("pg.errorRate가 1이어도 발송은 200이다")
	void pgErrorDoesNotFailSender() throws Exception {
		behave("""
			{"pg":{"errorRate":1}}""");

		assertThat(send(3, "hello").statusCode()).isEqualTo(200);
	}

	private long elapsedMs(long startNanos) {
		return (System.nanoTime() - startNanos) / 1_000_000;
	}

	private HttpResponse<String> send(long recipientId, String message) throws Exception {
		return send(post("/notifications/send", """
			{"recipientId":%d,"message":"%s"}""".formatted(recipientId, message)));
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
