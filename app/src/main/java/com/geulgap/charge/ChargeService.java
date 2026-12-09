package com.geulgap.charge;

import org.springframework.stereotype.Service;

// 충전의 순서를 지휘한다. @Transactional을 붙이지 않는다: PG를 부르는 동안 트랜잭션(과 DB 커넥션)을 잡지 않으려고.
@Service
class ChargeService {

	private final ChargeRecorder recorder;

	private final PgClient pgClient;

	ChargeService(ChargeRecorder recorder, PgClient pgClient) {
		this.recorder = recorder;
		this.pgClient = pgClient;
	}

	Charge charge(long memberId, long amount, String idempotencyKey) {
		Charge charge = recorder.create(memberId, amount, idempotencyKey);
		return pgClient.approve(charge.getId(), amount)
			.map((result) -> recorder.apply(charge.getId(), result))
			.orElse(charge);
	}

}
