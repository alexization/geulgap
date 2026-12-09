package com.geulgap.charge;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

import com.geulgap.point.MemberPoint;
import com.geulgap.point.MemberPointRepository;
import com.geulgap.point.PointHistoryType;
import com.geulgap.point.PointService;

// 충전의 트랜잭션들. ChargeService와 다른 빈이라서 프록시를 거쳐 @Transactional이 먹는다.
@Component
class ChargeRecorder {

	private final ChargeRepository charges;

	private final MemberPointRepository memberPoints;

	private final PointService pointService;

	ChargeRecorder(ChargeRepository charges, MemberPointRepository memberPoints, PointService pointService) {
		this.charges = charges;
		this.memberPoints = memberPoints;
		this.pointService = pointService;
	}

	// 같은 (회원, 멱등 키)의 충전. 부를 때마다 새 트랜잭션이라 그 순간까지 커밋된 줄이 보인다.
	@Transactional(readOnly = true)
	Optional<Charge> find(long memberId, String idempotencyKey) {
		return charges.findByMemberIdAndIdempotencyKey(memberId, idempotencyKey);
	}

	@Transactional(readOnly = true)
	Optional<Charge> findOwn(long memberId, long chargeId) {
		return charges.findByIdAndMemberId(chargeId, memberId);
	}

	// 복구 작업의 대상. 오래된 순이다.
	@Transactional(readOnly = true)
	List<Charge> findPendingBefore(Instant cutoff, int limit) {
		return charges.findByStatusAndCreatedAtBeforeOrderByCreatedAtAscIdAsc(ChargeStatus.PENDING, cutoff,
				Limit.of(limit));
	}

	// 트랜잭션 1. 한도 검사는 포인트 줄을 잠그지 않고 대기 중인 충전도 세지 않는다. 그래서 동시에 온 충전은 한도를 넘길 수 있다.
	@Transactional
	Charge create(long memberId, long amount, String idempotencyKey) {
		long balance = memberPoints.findById(memberId).orElseThrow().getBalance();
		if (balance + amount > MemberPoint.BALANCE_LIMIT) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		return charges.save(new Charge(memberId, amount, idempotencyKey));
	}

	// 트랜잭션 2. 트랜잭션 1의 엔티티를 넘겨받지 않고 다시 잠가 읽는다. 그사이 다른 쪽이 상태를 바꿨을 수 있다.
	// 이미 PENDING이 아니면 아무것도 하지 않는다. 한도는 보지 않는다(PG가 이미 승인했다).
	@Transactional
	Charge apply(long chargeId, boolean approved) {
		Charge charge = charges.findForUpdate(chargeId).orElseThrow();
		if (charge.getStatus() != ChargeStatus.PENDING) {
			return charge;
		}
		if (approved) {
			charge.complete();
			pointService.change(charge.getMemberId(), PointHistoryType.CHARGE, charge.getAmount(), charge.getId());
		}
		else {
			charge.fail();
		}
		return charge;
	}

}
