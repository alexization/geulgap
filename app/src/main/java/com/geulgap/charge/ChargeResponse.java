package com.geulgap.charge;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

record ChargeResponse(
	@Schema(description = "충전 id. 모의 PG에 보내는 주문번호가 이 값의 문자열이다")
	Long id,

	@Schema(description = "충전 금액(포인트)")
	long amount,

	@Schema(description = "상태. PENDING(대기, 결과를 아직 모름), COMPLETED(완료), FAILED(실패)")
	ChargeStatus status,

	@Schema(description = "충전을 만든 시각(UTC)")
	Instant createdAt) {

	static ChargeResponse from(Charge charge) {
		return new ChargeResponse(charge.getId(), charge.getAmount(), charge.getStatus(), charge.getCreatedAt());
	}

}
