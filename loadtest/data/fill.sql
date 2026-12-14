-- 마이그레이션만 된 빈 DB에 부하용 데이터를 채운다. 규칙은 README.md에 있다.
-- 줄마다 id를 직접 지정하므로, 표에 줄이 있으면 첫 INSERT가 기본 키 중복으로 멈춘다.

-- 컨테이너 안의 mysql 클라이언트는 문자셋을 latin1로 잡는다. 한글이 깨지지 않게 바꾼다.
SET NAMES utf8mb4;
-- 부모 줄이 있는지 찾아보는 일을 건너뛴다. 부모가 다 있는지는 파일 끝에서 센다.
SET SESSION foreign_key_checks = 0;
-- 채우는 문장이 슬로우 쿼리 로그와 슬로우 쿼리 수에 섞이지 않게 한다.
SET SESSION long_query_time = 1000;

SELECT NOW(6) AS at, 'start' AS done;

-- 임시 표라서 중간에 실패해도 세션이 끝나면 사라진다.
CREATE TEMPORARY TABLE seed_seq (n INT NOT NULL PRIMARY KEY);
-- 0~999를 두 번 곱해 1~1,000,000을 만든다. 재귀 깊이가 기본 한도(1000) 안이다.
INSERT INTO seed_seq
WITH RECURSIVE d AS (SELECT 0 AS n UNION ALL SELECT n + 1 FROM d WHERE n < 999)
SELECT a.n * 1000 + b.n + 1 FROM d a CROSS JOIN d b;

-- 이미 채운 DB에 다시 돌려 멈췄을 때 남은 프로시저가 다음 실행을 막지 않게 한다.
DROP PROCEDURE IF EXISTS seed_chunks;
DELIMITER //
-- stmt의 물음표 둘에 (1, 100000), (100001, 200000), …, upto까지 넣어 실행한다. 문장 하나가 트랜잭션 하나다.
CREATE PROCEDURE seed_chunks(IN stmt TEXT, IN upto INT)
BEGIN
  DECLARE lo INT DEFAULT 1;
  SET @seed_stmt = stmt;
  PREPARE s FROM @seed_stmt;
  WHILE lo <= upto DO
    SET @lo = lo, @hi = lo + 99999;
    EXECUTE s USING @lo, @hi;
    SET lo = lo + 100000;
  END WHILE;
  DEALLOCATE PREPARE s;
END//
DELIMITER ;

SELECT NOW(6) AS at, 'seed_seq' AS done;

-- 아래 문장들은 큰따옴표로 감싸서 안의 작은따옴표를 그대로 쓴다. sql_mode에 ANSI_QUOTES가 없어야 한다(MySQL 기본값).
CALL seed_chunks("INSERT INTO member (id, email, password_hash, nickname, created_at)
  SELECT n, CONCAT('member', n, '@example.com'), '$2a$10$qMvvIiZUZa5QO2HeD4PmHOaN7xXUTKwF5i.Pq4x31oQvCdwIj401y',
         CONCAT('회원', n), '2025-01-01 00:00:00' + INTERVAL n SECOND
  FROM seed_seq WHERE n BETWEEN ? AND ?", 1000000);
SELECT NOW(6) AS at, 'member' AS done;

INSERT INTO channel (id, creator_id, name, access_period)
SELECT n, n, CONCAT('채널', n), IF(n % 2 = 1, 'PERMANENT', 'LIMITED')
FROM seed_seq WHERE n <= 10000;
SELECT NOW(6) AS at, 'channel' AS done;

-- c0 + 1이 채널, k가 그 채널의 몇 번째 글인지다. 채널 1, 2, …, 10,000의 글을 하나씩 돌아가며 넣는다.
CALL seed_chunks("INSERT INTO post (id, channel_id, title, body, price, created_at, revision)
  SELECT n, c0 + 1, CONCAT('글 ', n), CONCAT('글 ', n, '의 본문. ', REPEAT('부하 테스트용 본문입니다. ', 28)),
         IF((c0 + k) % 5 = 0, 0, 100 * (1 + (37 * k + 11 * c0) % 100)),
         '2025-01-01 00:00:00' + INTERVAL n * 30 SECOND, 1
  FROM (SELECT n, (n - 1) % 10000 AS c0, (n - 1) DIV 10000 AS k FROM seed_seq WHERE n BETWEEN ? AND ?) t", 1000000);
SELECT NOW(6) AS at, 'post' AS done;

CALL seed_chunks("INSERT INTO charge (id, member_id, amount, status, idempotency_key, created_at)
  SELECT n, n, 300000, 'COMPLETED', CONCAT('seed-', n), '2026-01-01 00:00:00' + INTERVAL n SECOND
  FROM seed_seq WHERE n BETWEEN ? AND ?", 1000000);
SELECT NOW(6) AS at, 'charge' AS done;

-- 구매 공식은 여기에만 적는다. 딸린 줄은 넣은 purchase를 읽어서 만든다.
-- 구매 id를 순번 × 1,000,000 + 회원 id로 잡아 한 독자의 구매 셋이 디스크의 같은 쪽에 모이지 않게 한다.
--   실제 서비스에서 한 독자의 구매는 시간을 두고 생겨 흩어진다. 붙여 넣으면 보관함 조회가 실제보다 덜 읽는다.
-- 회원 id가 홀짝으로 번갈아 채널 1~100과 나머지 채널에서 고른다. 순번 0과 2는 같은 쪽이고 c0가 2만큼 달라 채널이 다르다.
-- c0에 더한 50과 4950은 창작자(회원 1~10,000)가 자기 채널의 글을 고르지 않게 하는 값이다. 빼면 회원 1, 2, 5, 200, 203, 204가 자기 글을 산다.
-- q는 그 채널의 유료 글 80개 가운데 몇 번째인지이고, k로 바꾸면 (c0 + k) % 5가 0이 아니다(무료 글을 피한다).
CALL seed_chunks("INSERT INTO purchase (id, reader_id, post_id, price, creator_id, created_at)
  SELECT t.id, t.r, p.id, p.price, ch.creator_id, '2026-02-01 00:00:00' + INTERVAL t.id * 5 SECOND
  FROM (SELECT r, 0 * 1000000 + r AS id, 10000 * (5 * (q DIV 4) + (1 + q % 4 + 5 - c0 % 5) % 5) + c0 + 1 AS post_id
        FROM (SELECT n AS r,
                     IF((n - 1 + 0) % 2 = 0, ((n - 1) DIV 2 + 0 + 50) % 100, 100 + ((n - 1) DIV 2 + 0 + 4950) % 9900) AS c0,
                     IF((n - 1 + 0) % 2 = 0, (n - 1) DIV 2 DIV 100 % 80, (n - 1) DIV 2 DIV 9900 % 80) AS q
              FROM seed_seq WHERE n BETWEEN ? AND ?) a) t
  JOIN post p ON p.id = t.post_id
  JOIN channel ch ON ch.id = p.channel_id", 1000000);
SELECT NOW(6) AS at, 'purchase 0' AS done;

CALL seed_chunks("INSERT INTO purchase (id, reader_id, post_id, price, creator_id, created_at)
  SELECT t.id, t.r, p.id, p.price, ch.creator_id, '2026-02-01 00:00:00' + INTERVAL t.id * 5 SECOND
  FROM (SELECT r, 1 * 1000000 + r AS id, 10000 * (5 * (q DIV 4) + (1 + q % 4 + 5 - c0 % 5) % 5) + c0 + 1 AS post_id
        FROM (SELECT n AS r,
                     IF((n - 1 + 1) % 2 = 0, ((n - 1) DIV 2 + 1 + 50) % 100, 100 + ((n - 1) DIV 2 + 1 + 4950) % 9900) AS c0,
                     IF((n - 1 + 1) % 2 = 0, (n - 1) DIV 2 DIV 100 % 80, (n - 1) DIV 2 DIV 9900 % 80) AS q
              FROM seed_seq WHERE n BETWEEN ? AND ?) a) t
  JOIN post p ON p.id = t.post_id
  JOIN channel ch ON ch.id = p.channel_id", 1000000);
SELECT NOW(6) AS at, 'purchase 1' AS done;

CALL seed_chunks("INSERT INTO purchase (id, reader_id, post_id, price, creator_id, created_at)
  SELECT t.id, t.r, p.id, p.price, ch.creator_id, '2026-02-01 00:00:00' + INTERVAL t.id * 5 SECOND
  FROM (SELECT r, 2 * 1000000 + r AS id, 10000 * (5 * (q DIV 4) + (1 + q % 4 + 5 - c0 % 5) % 5) + c0 + 1 AS post_id
        FROM (SELECT n AS r,
                     IF((n - 1 + 2) % 2 = 0, ((n - 1) DIV 2 + 2 + 50) % 100, 100 + ((n - 1) DIV 2 + 2 + 4950) % 9900) AS c0,
                     IF((n - 1 + 2) % 2 = 0, (n - 1) DIV 2 DIV 100 % 80, (n - 1) DIV 2 DIV 9900 % 80) AS q
              FROM seed_seq WHERE n BETWEEN ? AND ?) a) t
  JOIN post p ON p.id = t.post_id
  JOIN channel ch ON ch.id = p.channel_id", 1000000);
SELECT NOW(6) AS at, 'purchase 2' AS done;

-- 글마다 모이는 줄은 글 id의 범위로 나눈다. 한 글의 구매가 여러 구매 id 범위에 흩어져 있다.
CALL seed_chunks("INSERT INTO post_revision (post_id, revision, title, body)
  SELECT p.id, 1, p.title, p.body FROM post p
  WHERE p.id BETWEEN ? AND ? AND EXISTS (SELECT 1 FROM purchase pu WHERE pu.post_id = p.id)", 1000000);
SELECT NOW(6) AS at, 'post_revision' AS done;

CALL seed_chunks("INSERT INTO post_access (id, reader_id, post_id, revision, access_period)
  SELECT pu.id, pu.reader_id, pu.post_id, 1, ch.access_period
  FROM purchase pu JOIN post p ON p.id = pu.post_id JOIN channel ch ON ch.id = p.channel_id
  WHERE pu.id BETWEEN ? AND ?", 3000000);
SELECT NOW(6) AS at, 'post_access' AS done;

-- 문구는 NotificationService.notifySale과 같은 모양이다.
CALL seed_chunks("INSERT INTO notification (id, recipient_id, purchase_id, message, created_at)
  SELECT pu.id, pu.creator_id, pu.id, CONCAT('''', p.title, ''' 글이 ', pu.price, '포인트에 구매됐습니다'), pu.created_at
  FROM purchase pu JOIN post p ON p.id = pu.post_id
  WHERE pu.id BETWEEN ? AND ?", 3000000);
SELECT NOW(6) AS at, 'notification' AS done;

CALL seed_chunks("INSERT INTO point_history (id, member_id, type, amount, balance_after, source_id, created_at)
  SELECT c.id, c.member_id, 'CHARGE', c.amount, c.amount, c.id, c.created_at
  FROM charge c WHERE c.id BETWEEN ? AND ?", 1000000);
SELECT NOW(6) AS at, 'point_history charge' AS done;

-- 변동 뒤 잔액은 충전한 300,000에서 그 독자의 구매를 이 구매까지(id가 작거나 같은 것) 뺀 값이다.
CALL seed_chunks("INSERT INTO point_history (id, member_id, type, amount, balance_after, source_id, created_at)
  SELECT 1000000 + pu.id, pu.reader_id, 'PURCHASE', -pu.price,
         300000 - (SELECT SUM(q.price) FROM purchase q WHERE q.reader_id = pu.reader_id AND q.id <= pu.id),
         pu.id, pu.created_at
  FROM purchase pu WHERE pu.id BETWEEN ? AND ?", 3000000);
SELECT NOW(6) AS at, 'point_history purchase' AS done;

CALL seed_chunks("INSERT INTO post_sales_stat (post_id, creator_id, purchase_count, amount)
  SELECT post_id, creator_id, COUNT(*), SUM(price) FROM purchase
  WHERE post_id BETWEEN ? AND ? GROUP BY post_id, creator_id", 1000000);
SELECT NOW(6) AS at, 'post_sales_stat' AS done;

INSERT INTO creator_sales_stat (creator_id, purchase_count, amount)
SELECT creator_id, COUNT(*), SUM(price) FROM purchase GROUP BY creator_id;
SELECT NOW(6) AS at, 'creator_sales_stat' AS done;

CALL seed_chunks("INSERT INTO member_point (member_id, balance)
  SELECT reader_id, 300000 - SUM(price) FROM purchase
  WHERE reader_id BETWEEN ? AND ? GROUP BY reader_id", 1000000);
SELECT NOW(6) AS at, 'member_point' AS done;

DROP PROCEDURE seed_chunks;
DROP TEMPORARY TABLE seed_seq;

-- 옵티마이저가 쓰는 통계를 묶기 전에 확정한다. 통계는 DB 볼륨에 저장되어 되돌릴 때마다 같은 통계에서 시작한다.
ANALYZE TABLE member, member_point, channel, post, charge, purchase, post_access, notification, point_history,
  post_revision, post_sales_stat, creator_sales_stat;
SELECT NOW(6) AS at, 'analyze' AS done;

-- 채운 모양. 맞음이 전부 1이어야 한다. 외래 키 검사를 끄고 넣었으므로 부모가 없는 줄을 여기서 센다.
SELECT `이름`, `실제 값`, `기대 값`, `실제 값` = `기대 값` AS `맞음` FROM (
  SELECT 'member 줄 수' AS `이름`, (SELECT COUNT(*) FROM member) AS `실제 값`, 1000000 AS `기대 값`
  UNION ALL SELECT 'member_point 줄 수', (SELECT COUNT(*) FROM member_point), 1000000
  UNION ALL SELECT 'channel 줄 수', (SELECT COUNT(*) FROM channel), 10000
  UNION ALL SELECT 'post 줄 수', (SELECT COUNT(*) FROM post), 1000000
  UNION ALL SELECT 'charge 줄 수', (SELECT COUNT(*) FROM charge), 1000000
  UNION ALL SELECT 'purchase 줄 수', (SELECT COUNT(*) FROM purchase), 3000000
  UNION ALL SELECT 'post_access 줄 수', (SELECT COUNT(*) FROM post_access), 3000000
  UNION ALL SELECT 'notification 줄 수', (SELECT COUNT(*) FROM notification), 3000000
  UNION ALL SELECT 'point_history 줄 수', (SELECT COUNT(*) FROM point_history), 4000000
  UNION ALL SELECT 'post_revision 줄 수', (SELECT COUNT(*) FROM post_revision), 508002
  UNION ALL SELECT 'post_sales_stat 줄 수', (SELECT COUNT(*) FROM post_sales_stat), 508002
  UNION ALL SELECT 'creator_sales_stat 줄 수', (SELECT COUNT(*) FROM creator_sales_stat), 10000
  UNION ALL SELECT '무료 글', (SELECT COUNT(*) FROM post WHERE price = 0), 200000
  UNION ALL SELECT '무료 글이 20개가 아닌 채널',
    (SELECT COUNT(*) FROM channel c WHERE (SELECT COUNT(*) FROM post p WHERE p.channel_id = c.id AND p.price = 0) <> 20), 0
  UNION ALL SELECT '구매가 3건이 아닌 회원',
    (SELECT COUNT(*) FROM member m WHERE (SELECT COUNT(*) FROM purchase pu WHERE pu.reader_id = m.id) <> 3), 0
  UNION ALL SELECT '채널 1~100의 글에 간 구매',
    (SELECT COUNT(*) FROM purchase pu JOIN post p ON p.id = pu.post_id WHERE p.channel_id <= 100), 1500000
  UNION ALL SELECT '부모 없음 member_point.member_id',
    (SELECT COUNT(*) FROM member_point c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.member_id)), 0
  UNION ALL SELECT '부모 없음 channel.creator_id',
    (SELECT COUNT(*) FROM channel c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.creator_id)), 0
  UNION ALL SELECT '부모 없음 post.channel_id',
    (SELECT COUNT(*) FROM post c WHERE NOT EXISTS (SELECT 1 FROM channel p WHERE p.id = c.channel_id)), 0
  UNION ALL SELECT '부모 없음 charge.member_id',
    (SELECT COUNT(*) FROM charge c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.member_id)), 0
  UNION ALL SELECT '부모 없음 point_history.member_id',
    (SELECT COUNT(*) FROM point_history c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.member_id)), 0
  UNION ALL SELECT '부모 없음 purchase.reader_id',
    (SELECT COUNT(*) FROM purchase c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.reader_id)), 0
  UNION ALL SELECT '부모 없음 purchase.post_id',
    (SELECT COUNT(*) FROM purchase c WHERE NOT EXISTS (SELECT 1 FROM post p WHERE p.id = c.post_id)), 0
  UNION ALL SELECT '부모 없음 purchase.creator_id',
    (SELECT COUNT(*) FROM purchase c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.creator_id)), 0
  UNION ALL SELECT '부모 없음 post_access.reader_id',
    (SELECT COUNT(*) FROM post_access c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.reader_id)), 0
  UNION ALL SELECT '부모 없음 post_access.post_id',
    (SELECT COUNT(*) FROM post_access c WHERE NOT EXISTS (SELECT 1 FROM post p WHERE p.id = c.post_id)), 0
  UNION ALL SELECT '부모 없음 post_access.(post_id, revision)',
    (SELECT COUNT(*) FROM post_access c
     WHERE NOT EXISTS (SELECT 1 FROM post_revision p WHERE p.post_id = c.post_id AND p.revision = c.revision)), 0
  UNION ALL SELECT '부모 없음 post_revision.post_id',
    (SELECT COUNT(*) FROM post_revision c WHERE NOT EXISTS (SELECT 1 FROM post p WHERE p.id = c.post_id)), 0
  UNION ALL SELECT '부모 없음 post_sales_stat.post_id',
    (SELECT COUNT(*) FROM post_sales_stat c WHERE NOT EXISTS (SELECT 1 FROM post p WHERE p.id = c.post_id)), 0
  UNION ALL SELECT '부모 없음 post_sales_stat.creator_id',
    (SELECT COUNT(*) FROM post_sales_stat c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.creator_id)), 0
  UNION ALL SELECT '부모 없음 creator_sales_stat.creator_id',
    (SELECT COUNT(*) FROM creator_sales_stat c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.creator_id)), 0
  UNION ALL SELECT '부모 없음 notification.recipient_id',
    (SELECT COUNT(*) FROM notification c WHERE NOT EXISTS (SELECT 1 FROM member p WHERE p.id = c.recipient_id)), 0
  UNION ALL SELECT '부모 없음 notification.purchase_id',
    (SELECT COUNT(*) FROM notification c WHERE NOT EXISTS (SELECT 1 FROM purchase p WHERE p.id = c.purchase_id)), 0
) shape;
SELECT NOW(6) AS at, 'shape' AS done;
