package com.geulgap.post;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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
class PostTests {

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("창작자가 글을 쓰면 201과 본문이 들어간 글 응답을 준다")
	void writesPost() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		Instant before = Instant.now();

		HttpResponse<String> response = send("POST", "/posts", """
			{"title":"첫 글","body":"본문입니다","price":500}""", token);

		assertThat(response.statusCode()).isEqualTo(201);
		long postId = idOf(response.body());
		String createdAt = createdAtOf(response.body());
		assertThat(response.body()).isEqualTo("""
			{"id":%d,"channelId":%d,"title":"첫 글","price":500,"body":"본문입니다","createdAt":"%s"}"""
			.formatted(postId, channelId, createdAt));
		assertThat(Instant.parse(createdAt)).isBetween(before.minusSeconds(1), Instant.now());
	}

	@Test
	@DisplayName("채널이 없는 회원이 글을 쓰면 403이다")
	void rejectsWriterWithoutChannel() throws Exception {
		HttpResponse<String> response = send("POST", "/posts", """
			{"title":"채널 없음","body":"본문","price":0}""", tokenOf(signUp()));

		assertThat(response.statusCode()).isEqualTo(403);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	@ParameterizedTest
	@ValueSource(longs = { 0, 100, 100_000 })
	@DisplayName("가격 0, 100, 100,000은 글을 쓸 수 있다")
	void acceptsValidPrice(long price) throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);

		HttpResponse<String> response = send("POST", "/posts", """
			{"title":"제목","body":"본문","price":%d}""".formatted(price), token);

		assertThat(response.statusCode()).isEqualTo(201);
		assertThat(response.body()).contains("\"price\":" + price + ",");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"{\"title\":\"제목\",\"body\":\"본문\",\"price\":-100}",
			"{\"title\":\"제목\",\"body\":\"본문\",\"price\":50}",
			"{\"title\":\"제목\",\"body\":\"본문\",\"price\":150}",
			"{\"title\":\"제목\",\"body\":\"본문\",\"price\":100100}",
			"{\"title\":\"제목\",\"body\":\"본문\"}",
			"{\"title\":\"\",\"body\":\"본문\",\"price\":0}",
			"{\"title\":\"   \",\"body\":\"본문\",\"price\":0}",
			"{\"title\":\"TITLE_101\",\"body\":\"본문\",\"price\":0}",
			"{\"title\":\"제목\",\"body\":\"\",\"price\":0}",
			"{\"title\":\"제목\",\"body\":\"   \",\"price\":0}",
			"{\"title\":\"제목\",\"body\":\"BODY_20001\",\"price\":0}" })
	@DisplayName("가격 -100, 50, 150, 100,100과 가격 없음, 제목 0자와 공백만과 101자, 본문 0자와 공백만과 20,001자는 400이고 글이 생기지 않는다")
	void rejectsInvalidInput(String request) throws Exception {
		long memberId = signUp();
		String token = tokenOf(memberId);
		openChannel(token);

		HttpResponse<String> response = send("POST", "/posts",
				request.replace("TITLE_101", "가".repeat(101)).replace("BODY_20001", "가".repeat(20_001)), token);

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(jdbc.queryForObject(
				"select count(*) from post join channel on post.channel_id = channel.id where channel.creator_id = ?",
				Long.class, memberId))
			.isZero();
	}

	@Test
	@DisplayName("무료 글 상세는 토큰 없이도 본문이 보인다")
	void showsFreePostBodyWithoutToken() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		String written = send("POST", "/posts", """
			{"title":"무료 글","body":"누구나 읽는 본문","price":0}""", token).body();

		HttpResponse<String> response = send("GET", "/posts/" + idOf(written), null, null);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(written);
		assertThat(response.body()).contains("\"channelId\":" + channelId + ",", "\"body\":\"누구나 읽는 본문\"");
	}

	@Test
	@DisplayName("유료 글 상세는 토큰 없는 요청과 다른 회원에게 제목과 가격을 주고 body는 null이다. 창작자에게는 본문을 준다")
	void hidesPaidPostBodyExceptFromCreator() throws Exception {
		String creatorToken = tokenOf(signUp());
		long channelId = openChannel(creatorToken);
		String written = send("POST", "/posts", """
			{"title":"유료 글","body":"산 사람만 읽는 본문","price":1000}""", creatorToken).body();
		long postId = idOf(written);
		String createdAt = createdAtOf(written);
		String hidden = """
			{"id":%d,"channelId":%d,"title":"유료 글","price":1000,"body":null,"createdAt":"%s"}"""
			.formatted(postId, channelId, createdAt);

		HttpResponse<String> anonymous = send("GET", "/posts/" + postId, null, null);
		HttpResponse<String> other = send("GET", "/posts/" + postId, null, tokenOf(signUp()));
		HttpResponse<String> creator = send("GET", "/posts/" + postId, null, creatorToken);

		assertThat(anonymous.statusCode()).isEqualTo(200);
		assertThat(anonymous.body()).isEqualTo(hidden);
		assertThat(other.statusCode()).isEqualTo(200);
		assertThat(other.body()).isEqualTo(hidden);
		assertThat(creator.statusCode()).isEqualTo(200);
		assertThat(creator.body()).isEqualTo(written).contains("\"body\":\"산 사람만 읽는 본문\"");
	}

	@Test
	@DisplayName("없는 글 상세는 404다")
	void returnsNotFoundForUnknownPost() throws Exception {
		HttpResponse<String> response = send("GET", "/posts/" + Long.MAX_VALUE, null, null);

		assertThat(response.statusCode()).isEqualTo(404);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	@Test
	@DisplayName("글 상세에 만료된 토큰을 붙여 보내면 401이다")
	void rejectsExpiredTokenOnPostDetail() throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);
		long postId = idOf(send("POST", "/posts", """
			{"title":"무료 글","body":"본문","price":0}""", token).body());
		// 리소스 서버는 시계 오차 60초를 허용하므로 만료를 그보다 넉넉히 지난 시각으로 만든다.
		String expired = accessTokenIssuer.issue(signUp(), Instant.now().minus(Duration.ofHours(25)));

		HttpResponse<String> response = send("GET", "/posts/" + postId, null, expired);

		assertThat(response.statusCode()).isEqualTo(401);
	}

	@Test
	@DisplayName("토큰 없이 글을 쓰면 401이다")
	void rejectsWriteWithoutToken() throws Exception {
		HttpResponse<String> response = send("POST", "/posts", """
			{"title":"토큰 없음","body":"본문","price":0}""", null);

		assertThat(response.statusCode()).isEqualTo(401);
	}

	private long openChannel(String token) throws Exception {
		String body = send("POST", "/channels", """
			{"name":"내 채널"}""", token).body();
		return idOf(body);
	}

	private String tokenOf(long memberId) {
		return accessTokenIssuer.issue(memberId, Instant.now());
	}

	private static long idOf(String body) {
		return Long.parseLong(body.replaceFirst("^\\{\"id\":(\\d+),.*$", "$1"));
	}

	private static String createdAtOf(String body) {
		return body.replaceFirst("^.*\"createdAt\":\"([^\"]+)\"}$", "$1");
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
