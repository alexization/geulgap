package com.geulgap.charge;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

interface ChargeRepository extends JpaRepository<Charge, Long> {

	Optional<Charge> findByMemberIdAndIdempotencyKey(long memberId, String idempotencyKey);

	Optional<Charge> findByIdAndMemberId(long id, long memberId);

	List<Charge> findByStatusAndCreatedAtBeforeOrderByCreatedAtAscIdAsc(ChargeStatus status, Instant cutoff,
			Limit limit);

	// SELECT ... FOR UPDATE. 결과 반영이 같은 충전을 두 번 완료하지 않도록 잠그고 상태를 본다.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from Charge c where c.id = :id")
	Optional<Charge> findForUpdate(long id);

}
