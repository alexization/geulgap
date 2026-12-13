-- 언제 돌려도 성립해야 하는 규칙을 센다. 어긴 줄 수가 전부 0이면 통과다.
-- 진행 중인 구매가 있으면 검사 사이에 줄이 생겨 어긋나 보일 수 있다. 부하가 멈춘 뒤에 돌린다.

-- 컨테이너 안의 mysql 클라이언트는 문자셋을 latin1로 잡는다. 한글이 깨지지 않게 바꾼다.
SET NAMES utf8mb4;
-- 수백만 줄을 훑는 검사가 슬로우 쿼리 수를 올려 대시보드에 부하와 상관없는 값이 찍히지 않게 한다.
SET SESSION long_query_time = 1000;

SELECT '1 잔액 = 포인트 내역의 합' AS `검사`,
  (SELECT COUNT(*) FROM member_point mp
   LEFT JOIN (SELECT member_id, SUM(amount) AS total FROM point_history GROUP BY member_id) h ON h.member_id = mp.member_id
   WHERE mp.balance <> COALESCE(h.total, 0)) AS `어긴 줄 수`
UNION ALL SELECT '2 0 <= 잔액 <= 보유 한도(500,000)',
  (SELECT COUNT(*) FROM member_point WHERE balance < 0 OR balance > 500000)
UNION ALL SELECT '3 글별 통계 = 구매의 합',
  (SELECT COUNT(*) FROM (SELECT post_id, COUNT(*) AS cnt, SUM(price) AS total FROM purchase GROUP BY post_id) pu
   LEFT JOIN post_sales_stat st ON st.post_id = pu.post_id
   WHERE st.post_id IS NULL OR st.purchase_count <> pu.cnt OR st.amount <> pu.total)
  + (SELECT COUNT(*) FROM post_sales_stat st WHERE NOT EXISTS (SELECT 1 FROM purchase pu WHERE pu.post_id = st.post_id))
UNION ALL SELECT '4 창작자별 통계 = 구매의 합',
  (SELECT COUNT(*) FROM (SELECT creator_id, COUNT(*) AS cnt, SUM(price) AS total FROM purchase GROUP BY creator_id) pu
   LEFT JOIN creator_sales_stat st ON st.creator_id = pu.creator_id
   WHERE st.creator_id IS NULL OR st.purchase_count <> pu.cnt OR st.amount <> pu.total)
  + (SELECT COUNT(*) FROM creator_sales_stat st WHERE NOT EXISTS (SELECT 1 FROM purchase pu WHERE pu.creator_id = st.creator_id))
UNION ALL SELECT '5 구매마다 열람 권한 하나',
  (SELECT COUNT(*) FROM purchase pu
   WHERE NOT EXISTS (SELECT 1 FROM post_access a WHERE a.reader_id = pu.reader_id AND a.post_id = pu.post_id))
  + (SELECT COUNT(*) FROM post_access a
     WHERE NOT EXISTS (SELECT 1 FROM purchase pu WHERE pu.reader_id = a.reader_id AND pu.post_id = a.post_id))
UNION ALL SELECT '6 열람 권한이 가리키는 판이 있다',
  (SELECT COUNT(*) FROM post_access a
   WHERE NOT EXISTS (SELECT 1 FROM post_revision r WHERE r.post_id = a.post_id AND r.revision = a.revision))
UNION ALL SELECT '7 구매마다 판매 알림 하나',
  (SELECT COUNT(*) FROM purchase pu WHERE NOT EXISTS (SELECT 1 FROM notification n WHERE n.purchase_id = pu.id))
UNION ALL SELECT '8 구매마다 포인트 내역 하나',
  (SELECT COUNT(*) FROM purchase pu
   WHERE NOT EXISTS (SELECT 1 FROM point_history h WHERE h.type = 'PURCHASE' AND h.source_id = pu.id AND h.amount = -pu.price))
UNION ALL SELECT '9 (글, 독자)가 겹치는 구매가 없다',
  (SELECT COALESCE(SUM(cnt - 1), 0) FROM (SELECT COUNT(*) AS cnt FROM purchase GROUP BY post_id, reader_id HAVING cnt > 1) d)
UNION ALL SELECT '10 자기 글의 구매가 없다',
  (SELECT COUNT(*) FROM purchase pu JOIN post p ON p.id = pu.post_id JOIN channel ch ON ch.id = p.channel_id
   WHERE ch.creator_id = pu.reader_id)
-- 글의 지금 가격이 아니라 구매에 적힌 가격을 본다. 팔린 글을 무료로 바꾸는 것은 app이 허용한다.
UNION ALL SELECT '11 무료로 산 구매가 없다',
  (SELECT COUNT(*) FROM purchase WHERE price <= 0);
