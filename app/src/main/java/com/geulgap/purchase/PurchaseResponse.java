package com.geulgap.purchase;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

record PurchaseResponse(
	@Schema(description = "구매 id")
	Long id,

	@Schema(description = "산 글의 id")
	Long postId,

	@Schema(description = "구매 시점의 가격(포인트). 글의 가격이 뒤에 바뀌어도 그대로다")
	long price,

	@Schema(description = "구매 시각(UTC)")
	Instant createdAt) {

	static PurchaseResponse from(Purchase purchase) {
		return new PurchaseResponse(purchase.getId(), purchase.getPostId(), purchase.getPrice(), purchase.getCreatedAt());
	}

}
