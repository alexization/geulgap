package com.geulgap.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionTemplate;

import com.geulgap.TestcontainersConfiguration;
import com.geulgap.point.MemberPointRepository;
import com.geulgap.point.PointHistoryType;
import com.geulgap.point.PointService;
import com.geulgap.post.PostForPurchase;
import com.geulgap.post.PostService;

import jakarta.persistence.EntityManager;

// 구매의 순서가 왜 "포인트 줄 락 → 이미 구매했는지 → 글 조회"인지를, 순서를 일부러 틀리게 해서 보는 실험 둘이다.
// A: 글 조회(일반 조회)를 락보다 먼저 하면 락을 기다린 요청이 앞 요청의 구매를 보지 못하는가.
//    실제 구매(PurchaseService.purchase)와 다른 곳은 글 조회의 자리 하나다. 실제는 락 → 이미 구매했는지 → 글 조회이고,
//    실험은 글 조회 → 락 → 이미 구매했는지다. 열람 권한 부여와 자기 글, 무료 글 검사는 실험과 상관없어 뺐다.
// B: 유일 제약 위반이 난 트랜잭션에서 이어서 조회하고 커밋하면 무엇이 보이고 무엇이 일어나는가.
// 단언은 예상이 아니라 실제로 실행해서 나온 값에 걸었다.
// PurchaseTests와 같은 어노테이션만 붙여 같은 컨텍스트, 같은 MySQL, 같은 커넥션 풀(기본값 10)을 쓴다.
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class PurchaseOrderExperimentTests {

	static final long START_BALANCE = 10_000;

	static final long PRICE = 1_000;

	// 스레드마다 커넥션을 하나씩 잡고 기다리므로 커넥션 풀(기본값 10)을 꽉 채운다.
	static final int THREADS = 10;

	// PointTests는 1부터, PurchaseTests는 1조부터, BalanceExperimentTests는 2조부터 CHARGE 내역의 source_id를 센다. 3조부터 센다.
	static final AtomicLong sourceIds = new AtomicLong(3_000_000_000_000L);

	enum Result {

		SAVED, FOUND, UNIQUE_VIOLATION

	}

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TransactionTemplate tx;

	@Autowired
	PlatformTransactionManager transactionManager;

	@Autowired
	EntityManager em;

	@Autowired
	PurchaseRepository purchases;

	@Autowired
	MemberPointRepository memberPoints;

	@Autowired
	PostService postService;

	@Autowired
	PointService pointService;

	@Test
	@DisplayName("글 조회를 포인트 줄 락보다 먼저 하면, 락을 기다린 요청 9개가 앞 요청의 구매를 보지 못하고 저장하려다 유일 제약에 걸린다")
	void readingPostBeforeLockMissesEarlierPurchase() throws Exception {
		long postId = writePost(newMember());
		long readerId = newReader();
		CyclicBarrier allRead = new CyclicBarrier(THREADS);

		Map<Result, Integer> results = new EnumMap<>(Result.class);
		try (ExecutorService executor = Executors.newFixedThreadPool(THREADS)) {
			List<Future<Result>> requests = new ArrayList<>();
			for (int i = 0; i < THREADS; i++) {
				requests.add(executor.submit(() -> purchaseReadingPostFirst(readerId, postId, allRead)));
			}
			for (Future<Result> request : requests) {
				results.merge(request.get(60, TimeUnit.SECONDS), 1, Integer::sum);
			}
		}
		long purchaseCount = jdbc.queryForObject("select count(*) from purchase where reader_id = ?", Long.class, readerId);
		long balance = jdbc.queryForObject("select balance from member_point where member_id = ?", Long.class, readerId);
		System.out.printf("%n실험 A: 저장 %d, 기존 구매를 찾음 %d, 유일 제약 위반 %d, purchase %d줄, 잔액 %d%n%n",
				results.getOrDefault(Result.SAVED, 0), results.getOrDefault(Result.FOUND, 0),
				results.getOrDefault(Result.UNIQUE_VIOLATION, 0), purchaseCount, balance);

		assertThat(results).isEqualTo(Map.of(Result.SAVED, 1, Result.UNIQUE_VIOLATION, 9));
		assertThat(purchaseCount).isEqualTo(1);
		assertThat(balance).isEqualTo(9_000)
			.isEqualTo(jdbc.queryForObject("select sum(amount) from point_history where member_id = ?", Long.class, readerId));
	}

	@Test
	@DisplayName("유일 제약 위반이 난 트랜잭션에서 일반 조회는 먼저 커밋된 구매를 못 찾고 FOR SHARE는 찾는다. 그 트랜잭션은 커밋하려 하면 UnexpectedRollbackException이고, 새 트랜잭션은 찾는다")
	void readsAfterUniqueViolation() {
		long creatorId = newMember();
		long postId = writePost(creatorId);
		long readerId = newMember();
		TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
		requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

		Map<String, Object> seen = new LinkedHashMap<>();
		Throwable commit = catchThrowable(() -> tx.executeWithoutResult(status -> {
			seen.put("B의 커넥션(JPA)", ((Number) em.createNativeQuery("select connection_id()").getSingleResult()).longValue());
			seen.put("B의 커넥션(JDBC)", connectionId());
			seen.put("B의 첫 일반 조회", countPurchases(readerId, postId, ""));
			requiresNew.executeWithoutResult(s -> {
				seen.put("A의 커넥션", connectionId());
				purchases.save(new Purchase(readerId, postId, PRICE, creatorId));
			});
			try {
				purchases.save(new Purchase(readerId, postId, PRICE, creatorId));
			}
			catch (RuntimeException e) {
				seen.put("B의 저장", e.getClass().getSimpleName());
			}
			seen.put("(가) 일반 조회", countPurchases(readerId, postId, ""));
			seen.put("(나) FOR SHARE", countPurchases(readerId, postId, " for share"));
			seen.put("(가)(나)의 커넥션", connectionId());
		}));
		seen.put("(다) 커밋 시도", commit == null ? "예외 없음" : commit.getClass().getSimpleName());
		seen.put("(라) 새 트랜잭션의 일반 조회", countPurchases(readerId, postId, ""));
		System.out.printf("%n실험 B: %s%n%n", seen);

		assertThat(seen.get("B의 커넥션(JDBC)")).isEqualTo(seen.get("B의 커넥션(JPA)"))
			.isEqualTo(seen.get("(가)(나)의 커넥션"))
			.isNotEqualTo(seen.get("A의 커넥션"));
		assertThat(seen.get("B의 첫 일반 조회")).isEqualTo(0L);
		assertThat(seen.get("B의 저장")).isEqualTo("DataIntegrityViolationException");
		assertThat(seen.get("(가) 일반 조회")).isEqualTo(0L);
		assertThat(seen.get("(나) FOR SHARE")).isEqualTo(1L);
		assertThat(commit).isInstanceOf(UnexpectedRollbackException.class);
		assertThat(seen.get("(라) 새 트랜잭션의 일반 조회")).isEqualTo(1L);
	}

	// 실험용 순서: ⓐ 글 조회 → ⓑ 모두 ⓐ를 마칠 때까지 기다림 → ⓒ 포인트 줄 락 → ⓓ 이미 구매했는지 → ⓔ 저장과 차감.
	private Result purchaseReadingPostFirst(long readerId, long postId, CyclicBarrier allRead) {
		try {
			return tx.execute(status -> {
				PostForPurchase post = postService.findForPurchase(postId);
				await(allRead);
				memberPoints.findForUpdate(readerId);
				if (purchases.findByReaderIdAndPostId(readerId, postId).isPresent()) {
					return Result.FOUND;
				}
				Purchase purchase = purchases.save(new Purchase(readerId, postId, post.price(), post.creatorId()));
				pointService.change(readerId, PointHistoryType.PURCHASE, -post.price(), purchase.getId());
				return Result.SAVED;
			});
		}
		catch (DataIntegrityViolationException e) {
			return Result.UNIQUE_VIOLATION;
		}
	}

	private static void await(CyclicBarrier barrier) {
		try {
			barrier.await(10, TimeUnit.SECONDS);
		}
		catch (Exception e) {
			throw new IllegalStateException("스레드 " + THREADS + "개가 10초 안에 글 조회를 마치지 못했다", e);
		}
	}

	private long countPurchases(long readerId, long postId, String lock) {
		return jdbc.queryForObject("select count(*) from purchase where reader_id = ? and post_id = ?" + lock, Long.class,
				readerId, postId);
	}

	private long connectionId() {
		return jdbc.queryForObject("select connection_id()", Long.class);
	}

	// 창작자의 1,000원짜리 글 하나.
	private long writePost(long creatorId) {
		long channelId = insert("insert into channel (creator_id, name, access_period) values (?, '실험 채널', 'PERMANENT')",
				creatorId);
		return insert("insert into post (channel_id, title, body, price, created_at) values (?, '유료 글', '본문', ?, now(6))",
				channelId, PRICE);
	}

	// 잔액 10,000인 독자. 잔액 = 포인트 내역의 합이 성립하게 CHARGE 내역도 같이 넣는다.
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

}
