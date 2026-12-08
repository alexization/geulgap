CREATE TABLE member (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    email         VARCHAR(255) NOT NULL,
    password_hash VARCHAR(60)  NOT NULL,
    nickname      VARCHAR(20)  NOT NULL,
    created_at    DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_member_email UNIQUE (email)
);

CREATE TABLE member_point (
    member_id BIGINT NOT NULL,
    balance   BIGINT NOT NULL,
    PRIMARY KEY (member_id),
    CONSTRAINT fk_member_point_member FOREIGN KEY (member_id) REFERENCES member (id)
);
