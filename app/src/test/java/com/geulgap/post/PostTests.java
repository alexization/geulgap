package com.geulgap.post;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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

import jakarta.persistence.EntityManagerFactory;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class PostTests {

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Autowired
	EntityManagerFactory entityManagerFactory;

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

	@Test
	@DisplayName("창작자가 제목, 본문, 가격을 고치면 200이고 상세에 반영된다")
	void updatesPost() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		String written = send("POST", "/posts", """
			{"title":"처음 제목","body":"처음 본문","price":500}""", token).body();
		long postId = idOf(written);
		String updated = """
			{"id":%d,"channelId":%d,"title":"고친 제목","price":1000,"body":"고친 본문","createdAt":"%s"}"""
			.formatted(postId, channelId, createdAtOf(written));

		HttpResponse<String> response = send("PUT", "/posts/" + postId, """
			{"title":"고친 제목","body":"고친 본문","price":1000}""", token);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(updated);
		assertThat(send("GET", "/posts/" + postId, null, token).body()).isEqualTo(updated);
	}

	@Test
	@DisplayName("글을 지우면 204이고, post 줄은 남아 있으며 deleted_at이 채워진다")
	void deletesPost() throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);
		long postId = idOf(send("POST", "/posts", """
			{"title":"지울 글","body":"본문","price":0}""", token).body());
		Instant before = Instant.now();

		HttpResponse<String> response = send("DELETE", "/posts/" + postId, null, token);

		assertThat(response.statusCode()).isEqualTo(204);
		assertThat(response.body()).isEmpty();
		// 시각은 UTC로 저장된다.
		Instant deletedAt = jdbc.queryForObject("select deleted_at from post where id = ?", LocalDateTime.class, postId)
			.toInstant(ZoneOffset.UTC);
		assertThat(deletedAt).isBetween(before.minusSeconds(1), Instant.now());
	}

	@Test
	@DisplayName("유료 글을 무료로 고치면 토큰 없는 요청도 본문을 보고, 무료 글을 유료로 고치면 토큰 없는 요청에 body가 null이다")
	void changesBodyVisibilityWithPrice() throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);
		long paidId = idOf(send("POST", "/posts", """
			{"title":"유료 글","body":"유료 본문","price":1000}""", token).body());
		long freeId = idOf(send("POST", "/posts", """
			{"title":"무료 글","body":"무료 본문","price":0}""", token).body());

		send("PUT", "/posts/" + paidId, """
			{"title":"유료 글","body":"유료 본문","price":0}""", token);
		send("PUT", "/posts/" + freeId, """
			{"title":"무료 글","body":"무료 본문","price":500}""", token);

		assertThat(send("GET", "/posts/" + paidId, null, null).body()).contains("\"body\":\"유료 본문\"");
		assertThat(send("GET", "/posts/" + freeId, null, null).body()).contains("\"price\":500,", "\"body\":null");
	}

	@Test
	@DisplayName("남의 글 수정과 삭제는 403이고 글은 그대로다")
	void rejectsUpdateAndDeleteByOthers() throws Exception {
		String creatorToken = tokenOf(signUp());
		openChannel(creatorToken);
		String written = send("POST", "/posts", """
			{"title":"내 글","body":"내 본문","price":0}""", creatorToken).body();
		long postId = idOf(written);
		// 남도 채널을 가진 창작자다. 채널이 있어도 남의 글은 못 고친다.
		String otherToken = tokenOf(signUp());
		openChannel(otherToken);

		HttpResponse<String> update = send("PUT", "/posts/" + postId, """
			{"title":"남이 고침","body":"남의 본문","price":0}""", otherToken);
		HttpResponse<String> delete = send("DELETE", "/posts/" + postId, null, otherToken);

		assertThat(update.statusCode()).isEqualTo(403);
		assertThat(update.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(delete.statusCode()).isEqualTo(403);
		assertThat(delete.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(send("GET", "/posts/" + postId, null, null).body()).isEqualTo(written);
	}

	@Test
	@DisplayName("수정 요청의 입력 오류는 400이고 글은 그대로다. 없는 글이어도 입력 오류가 먼저다")
	void rejectsInvalidUpdate() throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);
		String written = send("POST", "/posts", """
			{"title":"제목","body":"본문","price":500}""", token).body();
		String invalid = """
			{"title":"제목","body":"본문","price":150}""";

		HttpResponse<String> response = send("PUT", "/posts/" + idOf(written), invalid, token);
		HttpResponse<String> unknown = send("PUT", "/posts/" + Long.MAX_VALUE, invalid, token);

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(unknown.statusCode()).isEqualTo(400);
		assertThat(send("GET", "/posts/" + idOf(written), null, token).body()).isEqualTo(written);
	}

	@Test
	@DisplayName("삭제된 글의 상세(창작자 포함), 수정, 다시 삭제는 전부 404다. 남이 해도 404다")
	void treatsDeletedPostAsMissing() throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);
		long postId = idOf(send("POST", "/posts", """
			{"title":"지울 글","body":"본문","price":0}""", token).body());
		send("DELETE", "/posts/" + postId, null, token);
		String update = """
			{"title":"고친 제목","body":"고친 본문","price":0}""";
		String otherToken = tokenOf(signUp());

		assertThat(send("GET", "/posts/" + postId, null, null).statusCode()).isEqualTo(404);
		assertThat(send("GET", "/posts/" + postId, null, token).statusCode()).isEqualTo(404);
		assertThat(send("PUT", "/posts/" + postId, update, token).statusCode()).isEqualTo(404);
		assertThat(send("DELETE", "/posts/" + postId, null, token).statusCode()).isEqualTo(404);
		assertThat(send("PUT", "/posts/" + postId, update, otherToken).statusCode()).isEqualTo(404);
		assertThat(send("DELETE", "/posts/" + postId, null, otherToken).statusCode()).isEqualTo(404);
	}

	@Test
	@DisplayName("없는 글의 수정과 삭제는 404다")
	void returnsNotFoundForUnknownPostUpdateAndDelete() throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);

		HttpResponse<String> update = send("PUT", "/posts/" + Long.MAX_VALUE, """
			{"title":"제목","body":"본문","price":0}""", token);
		HttpResponse<String> delete = send("DELETE", "/posts/" + Long.MAX_VALUE, null, token);

		assertThat(update.statusCode()).isEqualTo(404);
		assertThat(delete.statusCode()).isEqualTo(404);
	}

	// 테스트는 차례로 돌아서 이 테스트가 만든 글의 id는 그 전의 어떤 글보다 크다. post를 비우지 않고 그 id 범위만 놓고 단언한다.
	@Test
	@DisplayName("T16 목록을 넘기는 사이에 새 글이 올라옴: 끝까지 넘겨 모은 내 글은 살아 있는 글이 id 내림차순으로 한 번씩만 있다")
	void listsAllPostsWithoutDuplicatesWhileNewPostArrives() throws Exception {
		String token = tokenOf(signUp());
		openChannel(token);
		List<Long> written = new ArrayList<>();
		for (int i = 0; i < 45; i++) {
			written.add(idOf(send("POST", "/posts", """
				{"title":"글 %d","body":"본문","price":0}""".formatted(i), token).body()));
		}
		List<Long> deleted = List.of(written.get(3), written.get(24), written.get(25), written.get(44));
		for (long id : deleted) {
			send("DELETE", "/posts/" + id, null, token);
		}
		long smallestId = written.getFirst();

		HttpResponse<String> first = send("GET", "/posts", null, null);
		long newPostId = idOf(send("POST", "/posts", """
			{"title":"사이에 올라온 글","body":"본문","price":0}""", token).body());
		List<Long> seen = new ArrayList<>(postIdsOf(first.body()));
		String cursor = nextCursorOf(first.body());
		while (cursor != null) {
			String page = send("GET", "/posts?cursor=" + cursor, null, null).body();
			seen.addAll(postIdsOf(page));
			cursor = nextCursorOf(page);
		}

		List<Long> alive = new ArrayList<>(written);
		alive.removeAll(deleted);
		assertThat(seen.stream().filter(id -> id >= smallestId).toList()).isEqualTo(alive.reversed());
		assertThat(seen).doesNotContain(newPostId);
	}

	@Test
	@DisplayName("토큰 없이 글 목록이 200이고, 한 줄에 id, channelId, channelName, title, price, createdAt만 있고 body가 없다. 유료 글도 제목과 가격이 보인다")
	void listsPostsWithoutBody() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		String free = send("POST", "/posts", """
			{"title":"무료 글","body":"무료 본문","price":0}""", token).body();
		String paid = send("POST", "/posts", """
			{"title":"유료 글","body":"유료 본문","price":1000}""", token).body();

		HttpResponse<String> response = send("GET", "/posts", null, null);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).startsWith("""
			{"posts":[{"id":%d,"channelId":%d,"channelName":"내 채널","title":"유료 글","price":1000,"createdAt":"%s"},\
			{"id":%d,"channelId":%d,"channelName":"내 채널","title":"무료 글","price":0,"createdAt":"%s"},"""
			.formatted(idOf(paid), channelId, createdAtOf(paid), idOf(free), channelId, createdAtOf(free)));
		assertThat(response.body()).doesNotContain("\"body\"");
	}

	@Test
	@DisplayName("cursor=abc는 400이고 ProblemDetail이다. cursor=0은 200이고 빈 목록이다")
	void handlesInvalidAndZeroCursor() throws Exception {
		HttpResponse<String> invalid = send("GET", "/posts?cursor=abc", null, null);
		HttpResponse<String> zero = send("GET", "/posts?cursor=0", null, null);

		assertThat(invalid.statusCode()).isEqualTo(400);
		assertThat(invalid.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(zero.statusCode()).isEqualTo(200);
		assertThat(zero.body()).isEqualTo("""
			{"posts":[],"nextCursor":null}""");
	}

	@Test
	@DisplayName("채널에 글 45개를 쓰면 채널 목록이 20개, 20개, 5개로 넘어가고 마지막 nextCursor가 null이다. 다른 채널의 글은 섞이지 않는다")
	void pagesChannelPosts() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		String otherToken = tokenOf(signUp());
		openChannel(otherToken);
		List<Long> written = new ArrayList<>(writePosts(token, 30));
		writePosts(otherToken, 1);
		written.addAll(writePosts(token, 15));

		String first = send("GET", "/channels/" + channelId + "/posts", null, null).body();
		String second = send("GET", "/channels/" + channelId + "/posts?cursor=" + nextCursorOf(first), null, null).body();
		String third = send("GET", "/channels/" + channelId + "/posts?cursor=" + nextCursorOf(second), null, null).body();

		assertThat(postIdsOf(first)).isEqualTo(written.reversed().subList(0, 20));
		assertThat(postIdsOf(second)).isEqualTo(written.reversed().subList(20, 40));
		assertThat(postIdsOf(third)).isEqualTo(written.reversed().subList(40, 45));
		assertThat(nextCursorOf(third)).isNull();
	}

	@Test
	@DisplayName("글이 정확히 20개인 채널은 nextCursor가 null이다. 21개인 채널은 nextCursor가 20번째 글의 id이고 다음 페이지에 1개가 온다")
	void decidesNextPageAtBoundary() throws Exception {
		String twentyToken = tokenOf(signUp());
		long twentyChannelId = openChannel(twentyToken);
		writePosts(twentyToken, 20);
		String twentyOneToken = tokenOf(signUp());
		long twentyOneChannelId = openChannel(twentyOneToken);
		List<Long> twentyOne = writePosts(twentyOneToken, 21);

		String twenty = send("GET", "/channels/" + twentyChannelId + "/posts", null, null).body();
		String first = send("GET", "/channels/" + twentyOneChannelId + "/posts", null, null).body();
		String second = send("GET", "/channels/" + twentyOneChannelId + "/posts?cursor=" + nextCursorOf(first), null,
				null).body();

		assertThat(postIdsOf(twenty)).hasSize(20);
		assertThat(nextCursorOf(twenty)).isNull();
		assertThat(nextCursorOf(first)).isEqualTo(twentyOne.get(1).toString());
		assertThat(postIdsOf(second)).containsExactly(twentyOne.getFirst());
		assertThat(nextCursorOf(second)).isNull();
	}

	@Test
	@DisplayName("채널 목록의 첫 페이지 마지막 글을 지운 뒤 그 id를 cursor로 보내도 다음 페이지가 빠짐없이 온다")
	void pagesFromDeletedCursor() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		List<Long> written = writePosts(token, 25);
		String first = send("GET", "/channels/" + channelId + "/posts", null, null).body();
		String cursor = nextCursorOf(first);
		assertThat(send("DELETE", "/posts/" + cursor, null, token).statusCode()).isEqualTo(204);

		String second = send("GET", "/channels/" + channelId + "/posts?cursor=" + cursor, null, null).body();

		assertThat(postIdsOf(second)).isEqualTo(written.reversed().subList(20, 25));
		assertThat(nextCursorOf(second)).isNull();
	}

	@Test
	@DisplayName("삭제된 글은 채널 목록에 없다. 글이 없는 채널은 200이고 빈 목록이다")
	void listsChannelWithoutDeletedPosts() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		List<Long> written = writePosts(token, 3);
		send("DELETE", "/posts/" + written.get(1), null, token);
		long emptyChannelId = openChannel(tokenOf(signUp()));

		String posts = send("GET", "/channels/" + channelId + "/posts", null, null).body();
		HttpResponse<String> empty = send("GET", "/channels/" + emptyChannelId + "/posts", null, null);

		assertThat(postIdsOf(posts)).containsExactly(written.get(2), written.get(0));
		assertThat(empty.statusCode()).isEqualTo(200);
		assertThat(empty.body()).isEqualTo("""
			{"posts":[],"nextCursor":null}""");
	}

	@Test
	@DisplayName("없는 채널의 글 목록은 토큰 없이도 404이고 ProblemDetail이다")
	void rejectsMissingChannel() throws Exception {
		HttpResponse<String> response = send("GET", "/channels/" + Long.MAX_VALUE + "/posts", null, null);

		assertThat(response.statusCode()).isEqualTo(404);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
	}

	// 결정 기록 0001의 재료. OFFSET은 이 테스트 안에서만 쓴다. 같은 시나리오에서 keyset(채널 목록 API)도 같이 넘겨 본다.
	@Test
	@DisplayName("OFFSET으로 넘기면 사이에 올라온 새 글 때문에 같은 글이 두 번 나온다. keyset은 같은 시나리오에서 중복이 없다")
	void offsetRepeatsPostWhenNewPostArrives() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token);
		writePosts(token, 40);
		String offsetSql = "select id from post where channel_id = ? and deleted_at is null order by id desc limit 20 offset ?";

		List<Long> offsetFirst = jdbc.queryForList(offsetSql, Long.class, channelId, 0);
		String keysetFirst = send("GET", "/channels/" + channelId + "/posts", null, null).body();
		writePosts(token, 1);
		List<Long> offsetSecond = jdbc.queryForList(offsetSql, Long.class, channelId, 20);
		String keysetSecond = send("GET", "/channels/" + channelId + "/posts?cursor=" + nextCursorOf(keysetFirst), null,
				null).body();

		assertThat(offsetSecond.getFirst()).isEqualTo(offsetFirst.getLast());
		assertThat(offsetSecond.stream().filter(offsetFirst::contains)).hasSize(1);
		assertThat(postIdsOf(keysetSecond)).hasSize(20);
		assertThat(postIdsOf(keysetSecond).stream().filter(postIdsOf(keysetFirst)::contains)).isEmpty();
	}

	// 결정 기록의 재료. 0001은 채널을 조인하기 전의 SQL로 찍었다. 찍은 EXPLAIN 출력은 테스트 결과의 표준 출력에 남는다.
	@Test
	@DisplayName("두 목록 쿼리는 정렬 작업 없이 인덱스 순서대로 읽는다")
	void listQueriesReadInIndexOrder() throws Exception {
		List<Long> channelIds = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			channelIds.add(openChannel(tokenOf(signUp())));
		}
		List<Object[]> rows = new ArrayList<>();
		LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
		for (int i = 0; i < 5_000; i++) {
			rows.add(new Object[] { channelIds.get(i % 5), "글 " + i, "본문", 0, now, (i / 5) % 10 == 0 ? now : null });
		}
		jdbc.batchUpdate(
				"insert into post (channel_id, title, body, price, created_at, deleted_at) values (?, ?, ?, ?, ?, ?)",
				rows);
		jdbc.execute("analyze table post");
		// Hibernate가 내는 목록 SQL을 로그에서 옮겨 적었다. 리포지토리의 목록 쿼리를 바꾸면 여기도 손으로 맞춘다.
		String select = "select p1_0.id,p1_0.body,p1_0.channel_id,c1_0.id,c1_0.access_period,c1_0.creator_id,c1_0.name,"
				+ "p1_0.created_at,p1_0.deleted_at,p1_0.price,p1_0.title from post p1_0 join channel c1_0 on c1_0.id=p1_0.channel_id where ";
		List<Map<String, Object>> all = jdbc.queryForList(
				"explain " + select + "p1_0.deleted_at is null and p1_0.id<? order by p1_0.id desc limit ?",
				Long.MAX_VALUE, 21);
		List<Map<String, Object>> byChannel = jdbc.queryForList("explain " + select
				+ "c1_0.id=? and p1_0.deleted_at is null and p1_0.id<? order by p1_0.id desc limit ?",
				channelIds.getFirst(), Long.MAX_VALUE, 21);

		System.out.println("EXPLAIN 전체 글 목록: " + all);
		System.out.println("EXPLAIN 채널의 글 목록: " + byChannel);
		assertThat(all).extracting(row -> String.valueOf(row.get("Extra"))).noneMatch(e -> e.contains("Using filesort"));
		assertThat(byChannel).extracting(row -> String.valueOf(row.get("Extra")))
			.noneMatch(e -> e.contains("Using filesort"));
	}

	// 테스트는 차례로 돌아서 이 테스트가 쓴 글 20개가 전체 글 목록의 첫 페이지를 다 채운다.
	@Test
	@DisplayName("T17 서로 다른 채널의 글 20개 목록의 쿼리 수는 1번이다")
	void countsQueriesOfPostsAcrossChannels() throws Exception {
		List<Long> written = new ArrayList<>();
		List<String> channelNames = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			String token = tokenOf(signUp());
			String channelName = "채널 " + i;
			openChannel(token, channelName);
			written.addAll(writePosts(token, 1));
			channelNames.add(channelName);
		}
		Statistics statistics = clearedStatistics();

		String body = send("GET", "/posts", null, null).body();
		long queries = statistics.getPrepareStatementCount();

		assertThat(postIdsOf(body)).isEqualTo(written.reversed());
		assertThat(channelNamesOf(body)).isEqualTo(channelNames.reversed());
		assertThat(queries).isEqualTo(1);
	}

	@Test
	@DisplayName("한 채널의 글 20개 목록의 쿼리 수는 2번이다(채널이 있는지 확인 1번 + 목록 1번)")
	void countsQueriesOfChannelPosts() throws Exception {
		String token = tokenOf(signUp());
		long channelId = openChannel(token, "한 채널");
		List<Long> written = writePosts(token, 20);
		Statistics statistics = clearedStatistics();

		String body = send("GET", "/channels/" + channelId + "/posts", null, null).body();
		long queries = statistics.getPrepareStatementCount();

		assertThat(postIdsOf(body)).isEqualTo(written.reversed());
		assertThat(channelNamesOf(body)).hasSize(20).containsOnly("한 채널");
		assertThat(queries).isEqualTo(2);
	}

	private List<Long> writePosts(String token, int count) throws Exception {
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			ids.add(idOf(send("POST", "/posts", """
				{"title":"글 %d","body":"본문","price":0}""".formatted(i), token).body()));
		}
		return ids;
	}

	private static List<Long> postIdsOf(String body) {
		return Pattern.compile("\"id\":(\\d+),").matcher(body).results().map(m -> Long.parseLong(m.group(1))).toList();
	}

	private static String nextCursorOf(String body) {
		Matcher matcher = Pattern.compile("\"nextCursor\":(\\d+|null)}$").matcher(body);
		assertThat(matcher.find()).as("목록 응답이 아님: %s", body).isTrue();
		return matcher.group(1).equals("null") ? null : matcher.group(1);
	}

	private long openChannel(String token) throws Exception {
		return openChannel(token, "내 채널");
	}

	private long openChannel(String token, String name) throws Exception {
		String body = send("POST", "/channels", """
			{"name":"%s"}""".formatted(name), token).body();
		return idOf(body);
	}

	private static List<String> channelNamesOf(String body) {
		return Pattern.compile("\"channelName\":\"([^\"]*)\"").matcher(body).results().map(m -> m.group(1)).toList();
	}

	// 통계는 SessionFactory 전체의 누적값이다. 테스트가 차례로 돌아서 비운 뒤의 요청 하나만 잡힌다.
	private Statistics clearedStatistics() {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		statistics.clear();
		return statistics;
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
