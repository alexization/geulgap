package com.geulgap;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GeulgapApplicationTests {

	@Autowired
	JdbcTemplate jdbc;

	@Value("${local.server.port}")
	int port;

	@Value("${local.management.port}")
	int managementPort;

	@Test
	@DisplayName("Testcontainers의 MySQL 8.4에 붙고 Flyway가 돈다")
	void connectsToMysqlAndRunsFlyway() {
		assertThat(jdbc.queryForObject("select version()", String.class)).startsWith("8.4");
		assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history", Long.class)).isNotNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "/readyz", "/v3/api-docs", "/swagger-ui/index.html" })
	@DisplayName("상태 확인과 Swagger가 200을 준다")
	void servesHealthAndSwagger(String path) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();

		HttpResponse<Void> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

		assertThat(response.statusCode()).isEqualTo(200);
	}

	@Test
	@DisplayName("지표는 서비스 포트로 나가지 않고 관리 포트에서 토큰 없이 나온다")
	void exportsMetricsOnlyOnManagementPort() throws Exception {
		HttpClient client = HttpClient.newHttpClient();

		HttpResponse<Void> onServicePort = client.send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus")).build(),
				HttpResponse.BodyHandlers.discarding());
		assertThat(onServicePort.statusCode()).isIn(401, 404);

		client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/posts")).build(),
				HttpResponse.BodyHandlers.discarding());
		HttpResponse<String> metrics = client.send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/prometheus")).build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(metrics.statusCode()).isEqualTo(200);
		assertThat(metrics.body().lines())
			.anyMatch((line) -> line.startsWith("http_server_requests_seconds_bucket") && line.contains("uri=\"/posts\"")
					&& line.contains("le=\"0.2\""));
		assertThat(metrics.body()).contains("hikaricp_connections_active", "tomcat_threads_busy_threads");
	}

}
