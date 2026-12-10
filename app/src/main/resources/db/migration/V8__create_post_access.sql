-- 열람 권한. 구매와 같은 트랜잭션에서 생기므로 시각 칸을 두지 않는다
CREATE TABLE post_access (
    id        BIGINT NOT NULL AUTO_INCREMENT,
    reader_id BIGINT NOT NULL,
    post_id   BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_post_access_reader_post UNIQUE (reader_id, post_id),
    CONSTRAINT fk_post_access_reader FOREIGN KEY (reader_id) REFERENCES member (id),
    CONSTRAINT fk_post_access_post FOREIGN KEY (post_id) REFERENCES post (id)
);
