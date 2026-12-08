package com.geulgap.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.geulgap.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class TokenAuthTests {

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("가입하고 로그인해서 받은 토큰으로 GET /members/me를 부르면 200과 내 정보를 준다")
	void signUpLoginAndReadMe() throws Exception {
		String email = uniqueEmail();
		signUp(email);
		Long memberId = jdbc.queryForObject("select id from member where email = ?", Long.class, email);
		String body = post("/auth/login", """
			{"email":"%s","password":"password1"}""".formatted(email), null).body();
		String token = body.replaceFirst("^\\{\"accessToken\":\"([^\"]+)\"}$", "$1");

		HttpResponse<String> response = getMe(token);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo("""
			{"id":%d,"email":"%s","nickname":"글쓴이"}""".formatted(memberId, email));
	}

	@Test
	@DisplayName("토큰 없음, 만료된 토큰, 다른 키로 서명한 토큰은 각각 401이다")
	void rejectsMissingExpiredAndForeignTokens() throws Exception {
		long memberId = signUpAndGetId();
		// 리소스 서버는 시계 오차 60초를 허용하므로 만료를 그보다 넉넉히 지난 시각으로 만든다.
		String expired = expiredToken(memberId);
		SecretKeySpec otherKey = new SecretKeySpec("other-jwt-secret-0123456789abcdefgh".getBytes(StandardCharsets.UTF_8),
				"HmacSHA256");
		String foreign = new AccessTokenIssuer(NimbusJwtEncoder.withSecretKey(otherKey).build()).issue(memberId,
				Instant.now());

		for (String token : new String[] { null, expired, foreign }) {
			HttpResponse<String> response = getMe(token);

			assertThat(response.statusCode()).isEqualTo(401);
			assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
					(value) -> assertThat(value).startsWith("Bearer"));
		}
	}

	@Test
	@DisplayName("열린 경로에 만료된 토큰을 붙여 보내도 401이다")
	void rejectsExpiredTokenOnOpenPath() throws Exception {
		String email = uniqueEmail();

		HttpResponse<String> response = post("/members", """
			{"email":"%s","password":"password1","nickname":"글쓴이"}""".formatted(email),
				expiredToken(signUpAndGetId()));

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(jdbc.queryForObject("select count(*) from member where email = ?", Long.class, email)).isZero();
	}

	private String expiredToken(long memberId) {
		return accessTokenIssuer.issue(memberId, Instant.now().minus(Duration.ofHours(25)));
	}

	private long signUpAndGetId() throws Exception {
		String email = uniqueEmail();
		signUp(email);
		return jdbc.queryForObject("select id from member where email = ?", Long.class, email);
	}

	private void signUp(String email) throws Exception {
		post("/members", """
			{"email":"%s","password":"password1","nickname":"글쓴이"}""".formatted(email), null);
	}

	private HttpResponse<String> getMe(String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/members/me"));
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> post(String path, String body, String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body));
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static String uniqueEmail() {
		return UUID.randomUUID() + "@example.com";
	}

}
