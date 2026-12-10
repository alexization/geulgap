-- 구매 시점의 열람 기간
ALTER TABLE post_access
    ADD COLUMN access_period VARCHAR(20) NOT NULL;
