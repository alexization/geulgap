package com.geulgap.member;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.geulgap.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class SignUpTests {

	@Autowired
	JdbcTemplate jdbc;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("가입하면 201과 회원 정보를 주고, 잔액 0인 member_point 줄이 생긴다")
	void signUpCreatesMemberWithZeroBalance() throws Exception {
		String email = uniqueEmail();

		HttpResponse<String> response = signUp(email, "password1", "글쓴이");

		assertThat(response.statusCode()).isEqualTo(201);
		assertThat(response.body())
			.contains("\"email\":\"" + email + "\"")
			.contains("\"nickname\":\"글쓴이\"")
			.doesNotContain("password");
		Long memberId = jdbc.queryForObject("select id from member where email = ?", Long.class, email);
		assertThat(response.body()).contains("\"id\":" + memberId);
		assertThat(jdbc.queryForObject("select balance from member_point where member_id = ?", Long.class, memberId))
			.isZero();
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	@DisplayName("같은 이메일로 두 번째 가입은 409다. 대소문자만 달라도 같다")
	void rejectsDuplicateEmail(boolean upperCase) throws Exception {
		String email = uniqueEmail();
		signUp(email, "password1", "처음");

		HttpResponse<String> response = signUp(upperCase ? email.toUpperCase(Locale.ROOT) : email, "password2", "두번째");

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(jdbc.queryForObject("select count(*) from member where email = ?", Long.class, email)).isOne();
	}

	@ParameterizedTest(name = "{3}")
	@CsvSource({
		"ok@example.com, passwrd, 닉네임, 비밀번호 7자",
		"ok@example.com, 가가가가가가가가가가가가가가가가가가가가가가가가a, 닉네임, 비밀번호 73바이트",
		"not-an-email, password1, 닉네임, 형식이 틀린 이메일",
		"ok@example.com, password1, 닉, 닉네임 1자",
		"ok@example.com, password1, 닉네임닉네임닉네임닉네임닉네임닉네임닉네임, 닉네임 21자",
	})
	@DisplayName("입력 규칙을 어긴 가입은 400이다")
	void rejectsInvalidInput(String email, String password, String nickname, String reason) throws Exception {
		HttpResponse<String> response = signUp(email, password, nickname);

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	@Test
	@DisplayName("UTF-8로 72바이트인 비밀번호는 가입된다")
	void accepts72BytePassword() throws Exception {
		HttpResponse<String> response = signUp(uniqueEmail(), "가".repeat(24), "글쓴이");

		assertThat(response.statusCode()).isEqualTo(201);
	}

	private HttpResponse<String> signUp(String email, String password, String nickname) throws Exception {
		String body = """
			{"email":"%s","password":"%s","nickname":"%s"}""".formatted(email, password, nickname);
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/members"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static String uniqueEmail() {
		return UUID.randomUUID() + "@example.com";
	}

}
