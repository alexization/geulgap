-- 글의 내용 번호, 판, 열람 권한이 가리키는 판
ALTER TABLE post
    ADD COLUMN revision BIGINT NOT NULL DEFAULT 1;

CREATE TABLE post_revision (
    post_id  BIGINT       NOT NULL,
    revision BIGINT       NOT NULL,
    title    VARCHAR(100) NOT NULL,
    body     MEDIUMTEXT   NOT NULL,
    PRIMARY KEY (post_id, revision),
    CONSTRAINT fk_post_revision_post FOREIGN KEY (post_id) REFERENCES post (id)
);

ALTER TABLE post_access
    ADD COLUMN revision BIGINT NOT NULL,
    ADD CONSTRAINT fk_post_access_revision FOREIGN KEY (post_id, revision) REFERENCES post_revision (post_id, revision);
