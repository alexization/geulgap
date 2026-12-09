-- 복구 작업의 대상 쿼리(status = 'PENDING' and created_at < ? order by created_at, id)가 30초마다 돈다.
-- 같은 값 조건을 앞에, 범위 조건을 뒤에 둔다. InnoDB의 보조 인덱스는 끝에 id를 달고 있어서 정렬도 인덱스 순서 그대로다.
CREATE INDEX idx_charge_status_created_at ON charge (status, created_at);
