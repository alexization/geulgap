CREATE TABLE purchase (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    reader_id  BIGINT      NOT NULL,
    post_id    BIGINT      NOT NULL,
    price      BIGINT      NOT NULL,
    creator_id BIGINT      NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_purchase_reader FOREIGN KEY (reader_id) REFERENCES member (id),
    CONSTRAINT fk_purchase_post FOREIGN KEY (post_id) REFERENCES post (id),
    CONSTRAINT fk_purchase_creator FOREIGN KEY (creator_id) REFERENCES member (id)
);
