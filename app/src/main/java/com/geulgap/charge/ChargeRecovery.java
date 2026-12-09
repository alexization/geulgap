package com.geulgap.charge;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 복구 작업. 대기로 남은 충전을 모의 PG에 조회해 완료나 실패로 맞춘다.
// @Transactional을 붙이지 않는다: ChargeService와 같이 PG를 기다리는 동안 DB 커넥션을 잡지 않으려고.
@Component
class ChargeRecovery {

	private static final Logger log = LoggerFactory.getLogger(ChargeRecovery.class);

	// 승인 요청 하나가 PG에 매달리는 가장 긴 시간(9초 남짓)보다 넉넉히 길다. 그 뒤의 404는 "앞으로도 없음"이다.
	private static final Duration MIN_AGE = Duration.ofMinutes(1);

	// PG가 느릴 때 한 바퀴가 끝없이 길어지지 않게 묶는다. 남은 대상은 다음 바퀴가 가져간다.
	private static final int MAX_PER_ROUND = 100;

	private final ChargeRecorder recorder;

	private final PgClient pgClient;

	ChargeRecovery(ChargeRecorder recorder, PgClient pgClient) {
		this.recorder = recorder;
		this.pgClient = pgClient;
	}

	// 고정 지연이라 앞 바퀴가 끝난 뒤부터 센다. 두 바퀴가 겹치지 않는다. 첫 바퀴는 app이 뜬 직후다.
	// 예외가 밖으로 나가도 다음 바퀴는 돈다(반복 작업의 기본 오류 처리가 로그만 남기고 삼킨다).
	@Scheduled(fixedDelay = 30, timeUnit = TimeUnit.SECONDS)
	void recover() {
		for (Charge charge : recorder.findPendingBefore(Instant.now().minus(MIN_AGE), MAX_PER_ROUND)) {
			try {
				recover(charge);
			}
			catch (RuntimeException ex) {
				// 그 충전은 대기로 남고 다음 바퀴에 다시 대상이 된다. 한 건이 나머지를 막지 않는다.
				log.error("복구 작업이 충전을 처리하지 못했다. chargeId={}", charge.getId(), ex);
			}
		}
	}

	// PG 조회는 트랜잭션 밖이다. 결과 반영만 ChargeRecorder의 트랜잭션이다.
	private void recover(Charge charge) {
		switch (pgClient.lookup(charge.getId(), charge.getAmount())) {
			case APPROVED -> {
				log.info("PG 조회가 승인이라 완료로 바꾼다. chargeId={}", charge.getId());
				recorder.apply(charge.getId(), true);
			}
			case DECLINED -> {
				log.info("PG 조회가 거절이라 실패로 바꾼다. chargeId={}", charge.getId());
				recorder.apply(charge.getId(), false);
			}
			case NOT_FOUND -> {
				// 충전 줄에 실패 이유 칸이 없어서, 거절과의 구분은 이 로그로만 남는다.
				log.info("결제가 없어 실패로 바꾼다. chargeId={}", charge.getId());
				recorder.apply(charge.getId(), false);
			}
			case UNKNOWN -> {
			}
		}
	}

}
