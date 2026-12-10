package com.geulgap.purchase;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

@RestController
class PurchaseController {

	private final PurchaseService purchaseService;

	PurchaseController(PurchaseService purchaseService) {
		this.purchaseService = purchaseService;
	}

	// 이 독자가 이 글을 이미 구매했으면 그 구매를 200으로 준다. 자기 글이면 403, 글이 없거나 삭제됐으면 404, 무료 글이거나 잔액이 가격보다 적으면 409다.
	@PostMapping("/posts/{id}/purchase")
	PurchaseResponse purchase(@CurrentMemberId Long memberId, @PathVariable long id) {
		return PurchaseResponse.from(purchaseService.purchase(memberId, id));
	}

}
