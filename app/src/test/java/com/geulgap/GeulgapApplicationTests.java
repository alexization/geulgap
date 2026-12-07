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

	@Test
	@DisplayName("Testcontainers의 MySQL 8.4에 붙고 Flyway가 돈다")
	void connectsToMysqlAndRunsFlyway() {
		assertThat(jdbc.queryForObject("select version()", String.class)).startsWith("8.4");
		assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history", Long.class)).isNotNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "/actuator/health", "/v3/api-docs", "/swagger-ui/index.html" })
	@DisplayName("상태 확인과 Swagger가 200을 준다")
	void servesHealthAndSwagger(String path) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();

		HttpResponse<Void> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

		assertThat(response.statusCode()).isEqualTo(200);
	}

}
