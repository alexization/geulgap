package com.geulgap.channel;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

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

import com.geulgap.TestcontainersConfiguration;
import com.geulgap.auth.AccessTokenIssuer;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ChannelTests {

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("채널을 열면 201과 채널 응답을 주고, 열람 기간을 안 보내면 PERMANENT다. 토큰 없이 조회해도 같은 것을 본다")
	void opensChannelWithPermanentByDefault() throws Exception {
		String token = signUpAndGetToken();

		HttpResponse<String> response = send("POST", "/channels", """
			{"name":"첫 채널"}""", token);

		assertThat(response.statusCode()).isEqualTo(201);
		long channelId = channelIdOf(response.body());
		String expected = """
			{"id":%d,"name":"첫 채널","accessPeriod":"PERMANENT"}""".formatted(channelId);
		assertThat(response.body()).isEqualTo(expected);
		HttpResponse<String> found = send("GET", "/channels/" + channelId, null, null);
		assertThat(found.statusCode()).isEqualTo(200);
		assertThat(found.body()).isEqualTo(expected);
	}

	@Test
	@DisplayName("열람 기간을 LIMITED로 보내 열면 LIMITED로 저장되고, 없는 값은 400이다")
	void opensChannelWithLimitedAndRejectsUnknownAccessPeriod() throws Exception {
		HttpResponse<String> limited = send("POST", "/channels", """
			{"name":"기간 한정","accessPeriod":"LIMITED"}""", signUpAndGetToken());
		long memberId = signUp();
		HttpResponse<String> unknown = send("POST", "/channels", """
			{"name":"없는 값","accessPeriod":"FOREVER"}""", tokenOf(memberId));

		assertThat(limited.statusCode()).isEqualTo(201);
		assertThat(jdbc.queryForObject("select access_period from channel where id = ?", String.class,
				channelIdOf(limited.body())))
			.isEqualTo("LIMITED");
		assertThat(unknown.statusCode()).isEqualTo(400);
		assertThat(unknown.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(channelCountOf(memberId)).isZero();
	}

	@Test
	@DisplayName("같은 회원의 두 번째 개설은 409이고 channel 줄은 하나다")
	void rejectsSecondChannel() throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		send("POST", "/channels", """
			{"name":"첫 채널"}""", token);

		HttpResponse<String> response = send("POST", "/channels", """
			{"name":"두번째 채널"}""", token);

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(channelCountOf(memberId)).isOne();
	}

	@ParameterizedTest
	@ValueSource(ints = { 1, 31 })
	@DisplayName("이름이 1자나 31자면 400이다")
	void rejectsInvalidName(int length) throws Exception {
		long memberId = signUp();

		HttpResponse<String> response = send("POST", "/channels", """
			{"name":"%s"}""".formatted("가".repeat(length)), tokenOf(memberId));

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(channelCountOf(memberId)).isZero();
	}

	@Test
	@DisplayName("없는 채널 조회는 404다")
	void returnsNotFoundForUnknownChannel() throws Exception {
		HttpResponse<String> response = send("GET", "/channels/" + Long.MAX_VALUE, null, null);

		assertThat(response.statusCode()).isEqualTo(404);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	@Test
	@DisplayName("토큰 없이 채널을 열거나 고치면 401이다")
	void rejectsOpenAndUpdateWithoutToken() throws Exception {
		long channelId = channelIdOf(send("POST", "/channels", """
			{"name":"내 채널"}""", signUpAndGetToken()).body());

		HttpResponse<String> open = send("POST", "/channels", """
			{"name":"토큰 없음"}""", null);
		HttpResponse<String> update = send("PUT", "/channels/" + channelId, """
			{"name":"토큰 없음"}""", null);

		assertThat(open.statusCode()).isEqualTo(401);
		assertThat(update.statusCode()).isEqualTo(401);
		assertThat(jdbc.queryForObject("select name from channel where id = ?", String.class, channelId))
			.isEqualTo("내 채널");
	}

	@Test
	@DisplayName("창작자가 채널의 이름과 열람 기간을 고치면 200이고 조회에 반영된다")
	void updatesOwnChannel() throws Exception {
		String token = signUpAndGetToken();
		long channelId = channelIdOf(send("POST", "/channels", """
			{"name":"처음 이름"}""", token).body());

		HttpResponse<String> response = send("PUT", "/channels/" + channelId, """
			{"name":"고친 이름","accessPeriod":"LIMITED"}""", token);

		String expected = """
			{"id":%d,"name":"고친 이름","accessPeriod":"LIMITED"}""".formatted(channelId);
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(expected);
		assertThat(send("GET", "/channels/" + channelId, null, null).body()).isEqualTo(expected);
		// 수정은 통째로 바꾸므로 열람 기간을 빼면 PERMANENT로 돌아간다.
		assertThat(send("PUT", "/channels/" + channelId, """
			{"name":"고친 이름"}""", token).body()).contains("\"accessPeriod\":\"PERMANENT\"");
	}

	@Test
	@DisplayName("남의 채널 수정은 403이고 채널은 그대로다. 없는 채널 수정은 404다")
	void rejectsUpdatingOthersOrUnknownChannel() throws Exception {
		long channelId = channelIdOf(send("POST", "/channels", """
			{"name":"남의 채널"}""", signUpAndGetToken()).body());
		String otherToken = signUpAndGetToken();

		HttpResponse<String> others = send("PUT", "/channels/" + channelId, """
			{"name":"가로챈 이름","accessPeriod":"LIMITED"}""", otherToken);
		HttpResponse<String> unknown = send("PUT", "/channels/" + Long.MAX_VALUE, """
			{"name":"없는 채널"}""", otherToken);

		assertThat(others.statusCode()).isEqualTo(403);
		assertThat(others.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(send("GET", "/channels/" + channelId, null, null).body()).isEqualTo("""
			{"id":%d,"name":"남의 채널","accessPeriod":"PERMANENT"}""".formatted(channelId));
		assertThat(unknown.statusCode()).isEqualTo(404);
	}

	@Test
	@DisplayName("수정 요청의 입력 오류는 남의 채널이나 없는 채널에도 404, 403보다 먼저 400이다")
	void checksInputThenExistenceThenOwnership() throws Exception {
		long othersChannelId = channelIdOf(send("POST", "/channels", """
			{"name":"남의 채널"}""", signUpAndGetToken()).body());
		String token = signUpAndGetToken();

		HttpResponse<String> invalidOnOthers = send("PUT", "/channels/" + othersChannelId, """
			{"name":"가"}""", token);
		HttpResponse<String> invalidOnUnknown = send("PUT", "/channels/" + Long.MAX_VALUE, """
			{"name":"가"}""", token);

		assertThat(invalidOnOthers.statusCode()).isEqualTo(400);
		assertThat(invalidOnUnknown.statusCode()).isEqualTo(400);
	}

	private long channelCountOf(long memberId) {
		return jdbc.queryForObject("select count(*) from channel where creator_id = ?", Long.class, memberId);
	}

	private String tokenOf(long memberId) {
		return accessTokenIssuer.issue(memberId, Instant.now());
	}

	private static long channelIdOf(String body) {
		return Long.parseLong(body.replaceFirst("^\\{\"id\":(\\d+),.*$", "$1"));
	}

	private String signUpAndGetToken() throws Exception {
		return tokenOf(signUp());
	}

	private long signUp() throws Exception {
		String email = UUID.randomUUID() + "@example.com";
		send("POST", "/members", """
			{"email":"%s","password":"password1","nickname":"글쓴이"}""".formatted(email), null);
		return jdbc.queryForObject("select id from member where email = ?", Long.class, email);
	}

	private HttpResponse<String> send(String method, String path, String body, String token) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		if (body != null) {
			request.header("Content-Type", "application/json");
		}
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

}
