package com.geulgap.charge;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;

@RestController
class ChargeController {

	private final ChargeService chargeService;

	ChargeController(ChargeService chargeService) {
		this.chargeService = chargeService;
	}

	// 결과가 무엇이든 200이다. PG의 거절도 처리된 요청의 결과다. 헤더가 없으면 400이다.
	@PostMapping("/charges")
	ChargeResponse charge(@CurrentMemberId Long memberId,
			@Parameter(description = "멱등 키. 같은 회원이 같은 키로 보낸 요청은 같은 충전이다")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody ChargeRequest request) {
		return ChargeResponse.from(chargeService.charge(memberId, request.amount(), idempotencyKey));
	}

}
