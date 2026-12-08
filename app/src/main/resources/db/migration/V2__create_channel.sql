CREATE TABLE channel (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    creator_id    BIGINT      NOT NULL,
    name          VARCHAR(30) NOT NULL,
    access_period VARCHAR(20) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_channel_creator UNIQUE (creator_id),
    CONSTRAINT fk_channel_creator FOREIGN KEY (creator_id) REFERENCES member (id)
);
