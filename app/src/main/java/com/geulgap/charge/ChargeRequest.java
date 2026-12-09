package com.geulgap.charge;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

record ChargeRequest(
	@Schema(description = "충전 금액(포인트). 1,000~500,000의 1,000 단위", example = "10000")
	@NotNull @ChargeAmount
	Long amount) {
}
