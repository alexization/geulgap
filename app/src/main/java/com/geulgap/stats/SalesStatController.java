package com.geulgap.stats;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

@RestController
class SalesStatController {

	private final SalesStatService salesStatService;

	SalesStatController(SalesStatService salesStatService) {
		this.salesStatService = salesStatService;
	}

	// 요청한 창작자의 판매 통계를 준다. 숫자가 아닌 cursor는 타입 변환에 실패해 400이 된다.
	@GetMapping("/stats/sales")
	SalesStatResponse sales(@CurrentMemberId Long memberId, @RequestParam(required = false) Long cursor) {
		return salesStatService.find(memberId, cursor);
	}

}
