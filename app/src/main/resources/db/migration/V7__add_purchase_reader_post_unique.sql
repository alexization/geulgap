-- 한 독자는 글 하나를 한 번만 구매한다
ALTER TABLE purchase
    ADD CONSTRAINT uk_purchase_reader_post UNIQUE (reader_id, post_id);
