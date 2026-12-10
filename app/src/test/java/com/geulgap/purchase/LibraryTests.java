package com.geulgap.purchase;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import com.geulgap.TestcontainersConfiguration;
import com.geulgap.auth.AccessTokenIssuer;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class LibraryTests {

	// CHARGE 내역의 source_id를 센다. (type, source_id) 유일 제약에 걸리지 않게 5조부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(5_000_000_000_000L);

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AccessTokenIssuer accessTokenIssuer;

	@Value("${local.server.port}")
	int port;

	@Test
	@DisplayName("T16 보관함을 넘기는 사이에 새 구매가 생김")
	void pagesWhileNewPurchaseArrives() throws Exception {
		String creatorToken = tokenOf(signUp());
		List<Long> postIds = writePosts(creatorToken, 46, 100);
		long readerId = signUp();
		addCharge(readerId, 10_000);
		String readerToken = tokenOf(readerId);
		List<Long> purchased = new ArrayList<>();
		for (long postId : postIds.subList(0, 45)) {
			purchased.add(purchase(readerToken, postId));
		}

		HttpResponse<String> first = send("GET", "/library", null, readerToken);
		assertThat(first.statusCode()).isEqualTo(200);
		long added = purchase(readerToken, postIds.getLast());
		List<List<Long>> pages = new ArrayList<>();
		pages.add(purchaseIdsOf(first.body()));
		Long cursor = nextCursorOf(first.body());
		while (cursor != null) {
			String body = send("GET", "/library?cursor=" + cursor, null, readerToken).body();
			pages.add(purchaseIdsOf(body));
			cursor = nextCursorOf(body);
		}

		assertThat(pages).extracting(List::size).containsExactly(20, 20, 5);
		assertThat(pages.stream().flatMap(List::stream).toList()).isEqualTo(purchased.reversed());
		assertThat(purchaseIdsOf(send("GET", "/library", null, readerToken).body()).getFirst()).isEqualTo(added);
	}

	@Test
	@DisplayName("보관함은 글을 쓴 순서가 아니라 구매한 순서다")
	void listsInPurchaseOrder() throws Exception {
		String creatorToken = tokenOf(signUp());
		List<Long> written = writePosts(creatorToken, 2, 100);
		long postA = written.get(0);
		long postB = written.get(1);
		long readerId = signUp();
		addCharge(readerId, 1_000);
		String readerToken = tokenOf(readerId);
		purchase(readerToken, postB);
		purchase(readerToken, postA);

		String body = send("GET", "/library", null, readerToken).body();

		assertThat(postIdsOf(body)).containsExactly(postA, postB);
	}

	@Test
	@DisplayName("보관함에는 자기 구매만 있다")
	void listsOnlyOwnPurchases() throws Exception {
		long creatorId = signUp();
		String creatorToken = tokenOf(creatorId);
		List<Long> written = writePosts(creatorToken, 2, 100);
		long readerA = signUp();
		long readerB = signUp();
		addCharge(readerA, 1_000);
		addCharge(readerB, 1_000);
		long purchaseA = purchase(tokenOf(readerA), written.get(0));
		long purchaseB = purchase(tokenOf(readerB), written.get(1));

		assertThat(purchaseIdsOf(send("GET", "/library", null, tokenOf(readerA)).body())).containsExactly(purchaseA);
		assertThat(purchaseIdsOf(send("GET", "/library", null, tokenOf(readerB)).body())).containsExactly(purchaseB);
		assertThat(send("GET", "/library", null, creatorToken).body()).isEqualTo("{\"items\":[],\"nextCursor\":null}");
	}

	@Test
	@DisplayName("구매가 없는 독자의 보관함은 200이고 빈 목록이다")
	void showsEmptyLibrary() throws Exception {
		HttpResponse<String> response = send("GET", "/library", null, tokenOf(signUp()));

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo("{\"items\":[],\"nextCursor\":null}");
	}

	@Test
	@DisplayName("구매가 정확히 20건이면 nextCursor가 null이다. 21건이면 nextCursor가 20번째 항목의 purchaseId이고 다음 페이지에 1개가 온다")
	void decidesNextCursorAtPageBoundary() throws Exception {
		List<Long> postIds = writePosts(tokenOf(signUp()), 21, 100);
		long readerId = signUp();
		addCharge(readerId, 10_000);
		String readerToken = tokenOf(readerId);
		for (long postId : postIds.subList(0, 20)) {
			purchase(readerToken, postId);
		}

		String twenty = send("GET", "/library", null, readerToken).body();

		assertThat(purchaseIdsOf(twenty)).hasSize(20);
		assertThat(nextCursorOf(twenty)).isNull();

		long oldest = purchaseIdsOf(twenty).getLast();
		purchase(readerToken, postIds.getLast());
		String first = send("GET", "/library", null, readerToken).body();
		String second = send("GET", "/library?cursor=" + nextCursorOf(first), null, readerToken).body();

		assertThat(purchaseIdsOf(first)).hasSize(20);
		assertThat(nextCursorOf(first)).isEqualTo(purchaseIdsOf(first).getLast());
		assertThat(purchaseIdsOf(second)).containsExactly(oldest);
		assertThat(nextCursorOf(second)).isNull();
	}

	@Test
	@DisplayName("보관함을 볼 수 없는 경우와 커서")
	void rejectsOrNarrowsByCursor() throws Exception {
		List<Long> postIds = writePosts(tokenOf(signUp()), 2, 100);
		long readerId = signUp();
		long otherId = signUp();
		addCharge(readerId, 1_000);
		addCharge(otherId, 1_000);
		String readerToken = tokenOf(readerId);
		long own = purchase(readerToken, postIds.get(0));
		long others = purchase(tokenOf(otherId), postIds.get(1));

		HttpResponse<String> anonymous = send("GET", "/library", null, null);
		HttpResponse<String> notNumber = send("GET", "/library?cursor=abc", null, readerToken);
		HttpResponse<String> zero = send("GET", "/library?cursor=0", null, readerToken);
		HttpResponse<String> othersCursor = send("GET", "/library?cursor=" + others, null, readerToken);

		assertThat(anonymous.statusCode()).isEqualTo(401);
		assertThat(notNumber.statusCode()).isEqualTo(400);
		assertThat(notNumber.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(zero.statusCode()).isEqualTo(200);
		assertThat(zero.body()).isEqualTo("{\"items\":[],\"nextCursor\":null}");
		assertThat(othersCursor.statusCode()).isEqualTo(200);
		assertThat(purchaseIdsOf(othersCursor.body())).containsExactly(own);
	}

	@Test
	@DisplayName("목록 쿼리는 새 인덱스를 쓰고 정렬 작업이 없다")
	void listQueryReadsInIndexOrder() {
		long creatorId = insertMember();
		long channelId = insert("insert into channel (creator_id, name, access_period) values (?, '채널', 'PERMANENT')",
				creatorId);
		List<Long> postIds = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			postIds.add(insert(
					"insert into post (channel_id, title, body, price, created_at) values (?, '유료 글', '본문', 100, now(6))",
					channelId));
		}
		List<Long> readerIds = new ArrayList<>();
		List<Object[]> rows = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			long readerId = insertMember();
			readerIds.add(readerId);
			for (long postId : postIds) {
				rows.add(new Object[] { readerId, postId, creatorId });
			}
		}
		jdbc.batchUpdate(
				"insert into purchase (reader_id, post_id, price, creator_id, created_at) values (?, ?, 100, ?, now(6))", rows);
		jdbc.execute("analyze table purchase");
		// Hibernate가 내는 목록 SQL을 로그에서 옮겨 적었다. 리포지토리의 목록 쿼리를 바꾸면 여기도 손으로 맞춘다.
		List<Map<String, Object>> plan = jdbc.queryForList("explain " + LIST_SQL,
				readerIds.get(25), Long.MAX_VALUE, 21);

		System.out.println("EXPLAIN 보관함 목록: " + plan);
		assertThat(plan).extracting(row -> row.get("key")).containsExactly("idx_purchase_reader_id");
		assertThat(plan).extracting(row -> String.valueOf(row.get("Extra")))
			.noneMatch(e -> e.contains("Using filesort"));
	}

	static final String LIST_SQL = "select p1_0.id,p1_0.created_at,p1_0.creator_id,p1_0.post_id,p1_0.price,p1_0.reader_id "
			+ "from purchase p1_0 where p1_0.reader_id=? and p1_0.id<? order by p1_0.id desc limit ?";

	private long insertMember() {
		return insert("""
				insert into member (email, password_hash, nickname, created_at)
				values (concat(uuid(), '@example.com'), 'not-a-hash', '회원', now(6))""");
	}

	private long insert(String sql, Object... args) {
		KeyHolder keys = new GeneratedKeyHolder();
		jdbc.update(connection -> {
			PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
			for (int i = 0; i < args.length; i++) {
				statement.setObject(i + 1, args[i]);
			}
			return statement;
		}, keys);
		return keys.getKey().longValue();
	}

	private long purchase(String readerToken, long postId) throws Exception {
		return idOf(send("POST", "/posts/" + postId + "/purchase", null, readerToken).body());
	}

	private static List<Long> purchaseIdsOf(String body) {
		return longsOf(body, "\"purchaseId\":(\\d+)");
	}

	private static List<Long> postIdsOf(String body) {
		return longsOf(body, "\"postId\":(\\d+)");
	}

	private static List<Long> longsOf(String body, String regex) {
		List<Long> values = new ArrayList<>();
		Matcher matcher = Pattern.compile(regex).matcher(body);
		while (matcher.find()) {
			values.add(Long.parseLong(matcher.group(1)));
		}
		return values;
	}

	private static Long nextCursorOf(String body) {
		Matcher matcher = Pattern.compile("\"nextCursor\":(\\d+|null)").matcher(body);
		assertThat(matcher.find()).as("nextCursor 칸").isTrue();
		return matcher.group(1).equals("null") ? null : Long.parseLong(matcher.group(1));
	}

	private void addCharge(long memberId, long amount) {
		jdbc.update("update member_point set balance = balance + ? where member_id = ?", amount, memberId);
		jdbc.update("""
				insert into point_history (member_id, type, amount, balance_after, source_id, created_at)
				select ?, 'CHARGE', ?, balance, ?, now(6) from member_point where member_id = ?""",
				memberId, amount, sourceIds.incrementAndGet(), memberId);
	}

	private List<Long> writePosts(String creatorToken, int count, long price) throws Exception {
		send("POST", "/channels", """
			{"name":"내 채널"}""", creatorToken);
		List<Long> postIds = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			postIds.add(idOf(send("POST", "/posts", """
				{"title":"유료 글","body":"본문","price":%d}""".formatted(price), creatorToken).body()));
		}
		return postIds;
	}

	private String tokenOf(long memberId) {
		return accessTokenIssuer.issue(memberId, Instant.now());
	}

	private static long idOf(String body) {
		return Long.parseLong(body.replaceFirst("^\\{\"id\":(\\d+),.*$", "$1"));
	}

	private long signUp() throws Exception {
		String email = UUID.randomUUID() + "@example.com";
		send("POST", "/members", """
			{"email":"%s","password":"password1","nickname":"회원"}""".formatted(email), null);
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
