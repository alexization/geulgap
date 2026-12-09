package com.geulgap.point;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

@RestController
class PointController {

	private final PointService pointService;

	PointController(PointService pointService) {
		this.pointService = pointService;
	}

	@GetMapping("/points")
	BalanceResponse balance(@CurrentMemberId Long memberId) {
		return new BalanceResponse(pointService.balance(memberId));
	}

	// 숫자가 아닌 cursor는 타입 변환에 실패해 400이 된다.
	@GetMapping("/points/histories")
	PointHistoryListResponse histories(@CurrentMemberId Long memberId, @RequestParam(required = false) Long cursor) {
		return pointService.histories(memberId, cursor);
	}

}
