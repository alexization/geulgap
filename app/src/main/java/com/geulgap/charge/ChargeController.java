package com.geulgap.charge;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
class ChargeController {

	private final ChargeService chargeService;

	ChargeController(ChargeService chargeService) {
		this.chargeService = chargeService;
	}

	// 결과가 무엇이든 200이다. PG의 거절도 처리된 요청의 결과다. 헤더가 없거나 공백뿐이거나 64자를 넘으면 400이다.
	@PostMapping("/charges")
	ChargeResponse charge(@CurrentMemberId Long memberId,
			@Parameter(description = "멱등 키(1~64자, 대소문자를 가린다). 같은 회원이 같은 키로 보낸 요청은 같은 충전이다")
			@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 64) String idempotencyKey,
			@Valid @RequestBody ChargeRequest request) {
		return ChargeResponse.from(chargeService.charge(memberId, request.amount(), idempotencyKey));
	}

	// 대기를 받은 독자가 결과를 확인하는 길이다.
	@GetMapping("/charges/{id}")
	ChargeResponse find(@CurrentMemberId Long memberId, @PathVariable long id) {
		return ChargeResponse.from(chargeService.find(memberId, id));
	}

}
