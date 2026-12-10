package com.geulgap.purchase;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

@RestController
class PurchaseController {

	private final PurchaseService purchaseService;

	PurchaseController(PurchaseService purchaseService) {
		this.purchaseService = purchaseService;
	}

	// 이 독자가 이 글을 이미 구매했으면 그 구매를 200으로 준다. 자기 글이면 403, 글이 없거나 삭제됐으면 404, 무료 글이거나 잔액이 가격보다 적으면 409다.
	// 모의 발송이 실패하면 502이고 구매가 저장되지 않는다.
	@PostMapping("/posts/{id}/purchase")
	PurchaseResponse purchase(@CurrentMemberId Long memberId, @PathVariable long id) {
		return PurchaseResponse.from(purchaseService.purchase(memberId, id));
	}

	// 요청한 독자의 구매를 최근에 구매한 순서로 준다. 숫자가 아닌 cursor는 타입 변환에 실패해 400이 된다.
	@GetMapping("/library")
	LibraryResponse library(@CurrentMemberId Long memberId, @RequestParam(required = false) Long cursor) {
		return purchaseService.library(memberId, cursor);
	}

}
