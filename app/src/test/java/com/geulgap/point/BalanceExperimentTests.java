package com.geulgap.point;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

import com.geulgap.TestcontainersConfiguration;

import jakarta.persistence.EntityManager;

// 잔액 차감 방식 다섯 가지를 같은 조건으로 돌려 결과표를 출력한다. 시간은 출력만 하고, 단언은 맞아야 하는 것에만 건다.
// 속성을 따로 주지 않아 PointTests, PurchaseTests와 같은 컨텍스트, 같은 MySQL, 같은 커넥션 풀(기본값 10)을 쓴다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class BalanceExperimentTests {

	static final long START_BALANCE = 100_000;

	static final long PRICE = 1_000;

	static final int POSTS = 100;

	static final int THREADS = 32;

	// PointTests는 1부터, PurchaseTests는 1조부터 CHARGE 내역의 source_id를 센다. (type, source_id) 유일 제약에 걸리지 않게 2조부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(2_000_000_000_000L);

	enum Method {

		NO_LOCK("락 없음"),
		PESSIMISTIC("비관적 락"),
		OPTIMISTIC("낙관적 락(재시도 없음)"),
		OPTIMISTIC_RETRY("낙관적 락(재시도 3회)"),
		CONDITIONAL_UPDATE("조건부 UPDATE");

		final String label;

		Method(String label) {
			this.label = label;
		}

	}

	record Run(long millis, long purchases, Map<String, Long> failures, long balance, long historySum, long retries) {

		long failureCount() {
			return failures.values().stream().mapToLong(Long::longValue).sum();
		}

		boolean balanceCorrect() {
			return balance == START_BALANCE - PRICE * purchases && balance == historySum && balance >= 0;
		}

	}

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TransactionTemplate tx;

	@Autowired
	EntityManager em;

	@Autowired
	MemberPointRepository memberPoints;

	@Autowired
	PointHistoryRepository pointHistories;

	@Test
	@DisplayName("동시 구매 실험: 잔액 차감 방식 넷을 같은 조건으로 실행한다")
	void comparesBalanceDeductions() throws Exception {
		List<Long> postIds = writePosts();
		Method[] methods = Method.values();
		for (Method method : methods) {
			run(method, postIds); // 준비 실행. 측정하지 않는다
		}
		// 회마다 시작하는 방식을 하나씩 민다. 모든 방식이 첫째부터 다섯째 자리를 한 번씩 거친다.
		Map<Method, List<Run>> runs = new EnumMap<>(Method.class);
		for (int round = 0; round < methods.length; round++) {
			for (int i = 0; i < methods.length; i++) {
				Method method = methods[(round + i) % methods.length];
				runs.computeIfAbsent(method, m -> new ArrayList<>()).add(run(method, postIds));
			}
		}

		print(runs);
		SoftAssertions.assertSoftly(softly -> {
			for (Method method : List.of(Method.PESSIMISTIC, Method.CONDITIONAL_UPDATE)) {
				for (Run run : runs.get(method)) {
					softly.assertThat(run.balanceCorrect()).as(method.label + " 잔액이 맞는가 " + run).isTrue();
					softly.assertThat(run.failures()).as(method.label + " 실패").isEmpty();
					softly.assertThat(run.purchases()).as(method.label + " 구매 줄 수").isEqualTo(POSTS);
				}
			}
			for (Method method : List.of(Method.OPTIMISTIC, Method.OPTIMISTIC_RETRY)) {
				for (Run run : runs.get(method)) {
					softly.assertThat(run.balanceCorrect()).as(method.label + " 잔액이 맞는가 " + run).isTrue();
				}
			}
		});
	}

	// 새 독자 한 명이 글 100개를 한 건씩 동시에 산다. 스레드 32개가 래치에서 함께 출발한다.
	private Run run(Method method, List<Long> postIds) throws Exception {
		long readerId = newReader();
		AtomicLong retries = new AtomicLong();
		Map<String, Long> failures = new ConcurrentHashMap<>();
		CountDownLatch start = new CountDownLatch(1);
		long millis;
		try (ExecutorService executor = Executors.newFixedThreadPool(THREADS)) {
			List<Future<?>> requests = new ArrayList<>();
			for (long postId : postIds) {
				requests.add(executor.submit(() -> {
					start.await();
					try {
						purchase(method, readerId, postId, retries);
					}
					catch (RuntimeException e) {
						failures.merge(e.getClass().getSimpleName(), 1L, Long::sum);
					}
					return null;
				}));
			}
			long begin = System.nanoTime();
			start.countDown();
			for (Future<?> request : requests) {
				request.get();
			}
			millis = (System.nanoTime() - begin) / 1_000_000;
		}
		return new Run(millis,
				jdbc.queryForObject("select count(*) from purchase where reader_id = ?", Long.class, readerId),
				new TreeMap<>(failures),
				jdbc.queryForObject("select balance from member_point where member_id = ?", Long.class, readerId),
				jdbc.queryForObject("select sum(amount) from point_history where member_id = ?", Long.class, readerId),
				retries.get());
	}

	// 재시도는 트랜잭션 바깥에서 돈다. 다시 시도할 때마다 새 트랜잭션이라 포인트 줄을 새로 읽는다.
	private void purchase(Method method, long readerId, long postId, AtomicLong retries) {
		int attempts = method == Method.OPTIMISTIC_RETRY ? 1 + 3 : 1;
		for (int attempt = 1;; attempt++) {
			try {
				tx.executeWithoutResult(status -> purchaseInTransaction(method, readerId, postId));
				return;
			}
			catch (OptimisticLockingFailureException e) {
				if (attempt == attempts) {
					throw e;
				}
				retries.incrementAndGet();
			}
		}
	}

	// 다섯 가지가 같이 쓰는 구매 한 건: 글 조회 → 잔액 차감 → 구매 저장 → 포인트 내역 저장. 다른 것은 차감뿐이다.
	// Purchase와 Post는 다른 패키지의 패키지 전용 클래스라 JDBC로 읽고 쓴다.
	private void purchaseInTransaction(Method method, long readerId, long postId) {
		Map<String, Object> post = jdbc.queryForMap("""
				select p.price, c.creator_id from post p join channel c on c.id = p.channel_id
				where p.id = ? and p.deleted_at is null""", postId);
		long price = (Long) post.get("price");
		long balanceAfter = deduct(method, readerId, price);
		long purchaseId = insert("""
				insert into purchase (reader_id, post_id, price, creator_id, created_at) values (?, ?, ?, ?, now(6))""",
				readerId, postId, price, post.get("creator_id"));
		pointHistories.save(new PointHistory(readerId, PointHistoryType.PURCHASE, -price, balanceAfter, purchaseId));
	}

	// 잔액을 줄이고 줄인 뒤의 잔액을 돌려준다. JPA로 읽는 셋은 줄인 값을 커밋할 때 저장한다(실제 코드와 같다).
	private long deduct(Method method, long readerId, long price) {
		return switch (method) {
			case NO_LOCK -> spend(memberPoints.findById(readerId).orElseThrow(), price);
			case PESSIMISTIC -> spend(memberPoints.findForUpdate(readerId).orElseThrow(), price);
			case OPTIMISTIC, OPTIMISTIC_RETRY -> {
				VersionedMemberPoint point = em.find(VersionedMemberPoint.class, readerId);
				if (point.getBalance() < price) {
					throw new ErrorResponseException(HttpStatus.CONFLICT);
				}
				point.change(-price);
				yield point.getBalance();
			}
			case CONDITIONAL_UPDATE -> {
				if (jdbc.update("update member_point set balance = balance - ? where member_id = ? and balance >= ?",
						price, readerId, price) == 0) {
					throw new ErrorResponseException(HttpStatus.CONFLICT);
				}
				yield jdbc.queryForObject("select balance from member_point where member_id = ?", Long.class, readerId);
			}
		};
	}

	private static long spend(MemberPoint point, long price) {
		if (point.getBalance() < price) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		point.change(-price);
		return point.getBalance();
	}

	// 실험 전에 한 번 만들고 모든 실행이 같이 쓴다: 창작자 한 명의 1,000원짜리 글 100개.
	private List<Long> writePosts() {
		long creatorId = newMember();
		long channelId = insert("insert into channel (creator_id, name, access_period) values (?, '실험 채널', 'PERMANENT')",
				creatorId);
		List<Long> postIds = new ArrayList<>();
		for (int i = 0; i < POSTS; i++) {
			postIds.add(insert("""
					insert into post (channel_id, title, body, price, created_at) values (?, '유료 글', '본문', ?, now(6))""",
					channelId, PRICE));
		}
		return postIds;
	}

	// 잔액 100,000인 독자. 검증식이 성립하게 CHARGE 내역도 같이 넣는다(충전 하나가 남기는 줄과 같다).
	private long newReader() {
		long readerId = newMember();
		jdbc.update("insert into member_point (member_id, balance) values (?, ?)", readerId, START_BALANCE);
		jdbc.update("""
				insert into point_history (member_id, type, amount, balance_after, source_id, created_at)
				values (?, 'CHARGE', ?, ?, ?, now(6))""",
				readerId, START_BALANCE, START_BALANCE, sourceIds.incrementAndGet());
		return readerId;
	}

	private long newMember() {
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

	private static void print(Map<Method, List<Run>> runs) {
		StringBuilder out = new StringBuilder("\n동시 구매 실험 결과 (독자 1명, 시작 잔액 %d, %d원짜리 글 %d개, 스레드 %d)\n"
			.formatted(START_BALANCE, PRICE, POSTS, THREADS));
		for (Method method : Method.values()) {
			List<Run> results = runs.get(method);
			out.append("\n[").append(method.label).append("]\n");
			out.append("회 | 걸린 시간(ms) | 구매 줄 수 | 실패 | 최종 잔액 | 포인트 내역의 합 | 잔액이 맞는가 | 재시도\n");
			for (int i = 0; i < results.size(); i++) {
				Run run = results.get(i);
				out.append("%d | %d | %d | %d %s | %d | %d | %s | %d%n".formatted(i + 1, run.millis(), run.purchases(),
						run.failureCount(), run.failures(), run.balance(), run.historySum(),
						run.balanceCorrect() ? "맞음" : "틀림", run.retries()));
			}
			long[] millis = results.stream().mapToLong(Run::millis).sorted().toArray();
			out.append("걸린 시간 중앙값: ").append(millis[millis.length / 2]).append(" ms, 잔액이 맞은 횟수: ")
				.append(results.stream().filter(Run::balanceCorrect).count()).append("/").append(results.size()).append('\n');
		}
		System.out.println(out);
	}

}
