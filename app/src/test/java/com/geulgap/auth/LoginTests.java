package com.geulgap.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import com.geulgap.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class LoginTests {

	@Autowired
	JdbcTemplate jdbc;

	@Value("${local.server.port}")
	int port;

	@Value("${JWT_SECRET}")
	String jwtSecret;

	@Test
	@DisplayName("맞는 이메일과 비밀번호로 로그인하면 200과 HS256으로 서명된 24시간짜리 토큰을 준다")
	void issuesAccessToken() throws Exception {
		String email = uniqueEmail();
		signUp(email, "password1");
		Long memberId = jdbc.queryForObject("select id from member where email = ?", Long.class, email);

		Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		HttpResponse<String> response = login(email, "password1");
		Instant after = Instant.now();

		assertThat(response.statusCode()).isEqualTo(200);
		Jwt jwt = decode(accessToken(response.body()));
		assertThat(jwt.getHeaders()).containsEntry("alg", "HS256");
		assertThat(jwt.getSubject()).isEqualTo(String.valueOf(memberId));
		assertThat(jwt.getIssuedAt()).isBetween(before, after);
		assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofHours(24));
	}

	@Test
	@DisplayName("가입 때와 대소문자가 다른 이메일로도 로그인된다")
	void logsInWithDifferentCaseEmail() throws Exception {
		String email = uniqueEmail();
		signUp(email, "password1");

		HttpResponse<String> response = login(email.toUpperCase(Locale.ROOT), "password1");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).startsWith("{\"accessToken\":\"");
	}

	@Test
	@DisplayName("없는 이메일과 틀린 비밀번호는 상태 코드와 본문이 같은 401이다")
	void rejectsUnknownEmailAndWrongPasswordAlike() throws Exception {
		String email = uniqueEmail();
		signUp(email, "password1");

		HttpResponse<String> unknownEmail = login(uniqueEmail(), "password1");
		HttpResponse<String> wrongPassword = login(email, "password2");
		// BCrypt는 해시할 때만 72바이트 초과를 거절한다. 비교에서는 그냥 틀린 비밀번호다.
		HttpResponse<String> overlongPassword = login(email, "가".repeat(25));

		assertThat(unknownEmail.statusCode()).isEqualTo(401);
		assertThat(wrongPassword.statusCode()).isEqualTo(401);
		assertThat(wrongPassword.body()).isEqualTo(unknownEmail.body());
		assertThat(overlongPassword.statusCode()).isEqualTo(401);
		assertThat(wrongPassword.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	private Jwt decode(String token) {
		SecretKeySpec key = new SecretKeySpec(jwtSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
		return NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build().decode(token);
	}

	private static String accessToken(String body) {
		return body.replaceFirst("^\\{\"accessToken\":\"([^\"]+)\"}$", "$1");
	}

	private HttpResponse<String> signUp(String email, String password) throws Exception {
		return post("/members", """
			{"email":"%s","password":"%s","nickname":"글쓴이"}""".formatted(email, password));
	}

	private HttpResponse<String> login(String email, String password) throws Exception {
		return post("/auth/login", """
			{"email":"%s","password":"%s"}""".formatted(email, password));
	}

	private HttpResponse<String> post(String path, String body) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static String uniqueEmail() {
		return UUID.randomUUID() + "@example.com";
	}

}
