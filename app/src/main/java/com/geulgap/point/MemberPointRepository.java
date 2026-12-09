package com.geulgap.point;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface MemberPointRepository extends JpaRepository<MemberPoint, Long> {

	// SELECT ... FOR UPDATE. 잔액을 바꾸는 쪽은 이것으로 읽어야 동시에 바꾼 값 하나가 사라지지 않는다.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select p from MemberPoint p where p.memberId = :memberId")
	Optional<MemberPoint> findForUpdate(long memberId);

}
