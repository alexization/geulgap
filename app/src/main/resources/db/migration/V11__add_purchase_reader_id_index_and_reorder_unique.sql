-- 보관함의 목록 쿼리(reader_id = ? and id < ? order by id desc limit 21)가 정렬 없이 읽는다.
CREATE INDEX idx_purchase_reader_id ON purchase (reader_id, id);
-- 유일 제약이 (reader_id, post_id)이면 위 인덱스와 비용이 같게 나와 MySQL 8.4가 그쪽을 고르고 정렬한다.
-- 칸 순서만 바꿔 독자로 시작하는 인덱스를 위의 것 하나로 둔다. 한 독자가 글 하나를 한 번만 구매한다는 뜻은 같다.
ALTER TABLE purchase
    DROP INDEX uk_purchase_reader_post,
    ADD CONSTRAINT uk_purchase_post_reader UNIQUE (post_id, reader_id);
