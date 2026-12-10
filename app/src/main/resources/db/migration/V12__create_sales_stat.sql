-- 글당 한 줄. 첫 구매 때 생긴다.
CREATE TABLE post_sales_stat (
    post_id        BIGINT NOT NULL,
    creator_id     BIGINT NOT NULL,
    purchase_count BIGINT NOT NULL,
    amount         BIGINT NOT NULL,
    PRIMARY KEY (post_id),
    CONSTRAINT fk_post_sales_stat_post FOREIGN KEY (post_id) REFERENCES post (id),
    CONSTRAINT fk_post_sales_stat_creator FOREIGN KEY (creator_id) REFERENCES member (id)
);

-- 창작자의 글별 통계 목록(creator_id = ? and post_id < ? order by post_id desc limit 21)이 정렬 없이 읽는다.
CREATE INDEX idx_post_sales_stat_creator_post ON post_sales_stat (creator_id, post_id);

-- 창작자당 한 줄. 첫 구매 때 생긴다.
CREATE TABLE creator_sales_stat (
    creator_id     BIGINT NOT NULL,
    purchase_count BIGINT NOT NULL,
    amount         BIGINT NOT NULL,
    PRIMARY KEY (creator_id),
    CONSTRAINT fk_creator_sales_stat_creator FOREIGN KEY (creator_id) REFERENCES member (id)
);
