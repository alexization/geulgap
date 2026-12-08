CREATE TABLE post (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    channel_id BIGINT       NOT NULL,
    title      VARCHAR(100) NOT NULL,
    body       MEDIUMTEXT   NOT NULL,
    price      BIGINT       NOT NULL,
    created_at DATETIME(6)  NOT NULL,
    deleted_at DATETIME(6)  NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_post_channel FOREIGN KEY (channel_id) REFERENCES channel (id)
);
