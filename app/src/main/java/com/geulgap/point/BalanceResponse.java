package com.geulgap.point;

import io.swagger.v3.oas.annotations.media.Schema;

record BalanceResponse(
	@Schema(description = "잔액(포인트)")
	long balance) {
}
