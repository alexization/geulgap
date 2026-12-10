CREATE TABLE notification (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    recipient_id BIGINT       NOT NULL,
    purchase_id  BIGINT       NOT NULL,
    message      VARCHAR(255) NOT NULL,
    created_at   DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    -- 구매 한 건에 알림 하나다.
    CONSTRAINT uk_notification_purchase UNIQUE (purchase_id),
    CONSTRAINT fk_notification_recipient FOREIGN KEY (recipient_id) REFERENCES member (id),
    CONSTRAINT fk_notification_purchase FOREIGN KEY (purchase_id) REFERENCES purchase (id)
);

-- 알림 목록(recipient_id = ? and id < ? order by id desc limit 21)이 정렬 없이 읽는다.
CREATE INDEX idx_notification_recipient_id ON notification (recipient_id, id);
