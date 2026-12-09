CREATE TABLE charge (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    member_id       BIGINT      NOT NULL,
    amount          BIGINT      NOT NULL,
    status          VARCHAR(20) NOT NULL,
    -- 기본 정렬 규칙은 대소문자를 가리지 않는다. 클라이언트가 보낸 키는 바이트 그대로 비교한다.
    idempotency_key VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    created_at      DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_charge_member_idempotency_key UNIQUE (member_id, idempotency_key),
    CONSTRAINT fk_charge_member FOREIGN KEY (member_id) REFERENCES member (id)
);

-- source_id는 type에 따라 충전이나 구매를 가리켜서 FK가 없다. (type, source_id) 유일 제약이 "충전 하나에 포인트 한 번"의 마지막 방어선이다.
CREATE TABLE point_history (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    member_id     BIGINT      NOT NULL,
    type          VARCHAR(20) NOT NULL,
    amount        BIGINT      NOT NULL,
    balance_after BIGINT      NOT NULL,
    source_id     BIGINT      NOT NULL,
    created_at    DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_point_history_type_source UNIQUE (type, source_id),
    CONSTRAINT fk_point_history_member FOREIGN KEY (member_id) REFERENCES member (id)
);
