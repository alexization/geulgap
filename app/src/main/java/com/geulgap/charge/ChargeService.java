package com.geulgap.charge;

import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.ErrorResponseException;

// 충전의 순서를 지휘한다. @Transactional을 붙이지 않는다: PG를 부르는 동안 트랜잭션(과 DB 커넥션)을 잡지 않으려고.
@Service
class ChargeService {

	private final ChargeRecorder recorder;

	private final PgClient pgClient;

	ChargeService(ChargeRecorder recorder, PgClient pgClient) {
		this.recorder = recorder;
		this.pgClient = pgClient;
	}

	// 차례로 온 재요청은 먼저 찾아서 거르고(한도 검사 앞이다), 동시에 온 요청은 저장의 유일 제약이 거른다.
	Charge charge(long memberId, long amount, String idempotencyKey) {
		Optional<Charge> existing = recorder.find(memberId, idempotencyKey);
		if (existing.isPresent()) {
			return replay(existing.get(), amount);
		}
		Charge charge;
		try {
			charge = recorder.create(memberId, amount, idempotencyKey);
		}
		catch (DataIntegrityViolationException ex) {
			// 실패한 트랜잭션은 끝났다. 그 안에서는 스냅샷 때문에 먼저 커밋된 충전이 안 보여서, 새 트랜잭션으로 다시 찾는다.
			return replay(recorder.find(memberId, idempotencyKey).orElseThrow(() -> ex), amount);
		}
		return pgClient.approve(charge.getId(), amount)
			.map((result) -> recorder.apply(charge.getId(), result == PaymentStatus.APPROVED))
			.orElse(charge);
	}

	// 남의 충전도 없는 충전과 같이 404다. 남의 충전이 있다는 것조차 알리지 않는다.
	Charge find(long memberId, long chargeId) {
		return recorder.findOwn(memberId, chargeId).orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

	// 이미 있는 충전을 지금 상태 그대로 준다. PG를 다시 부르지 않는다.
	private Charge replay(Charge existing, long amount) {
		if (existing.getAmount() != amount) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		return existing;
	}

}
