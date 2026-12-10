package com.geulgap.notification;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

@RestController
class NotificationController {

	private final NotificationService notificationService;

	NotificationController(NotificationService notificationService) {
		this.notificationService = notificationService;
	}

	// 요청한 회원이 받은 판매 알림을 최근 순서로 준다. 숫자가 아닌 cursor는 타입 변환에 실패해 400이 된다.
	@GetMapping("/notifications")
	NotificationListResponse notifications(@CurrentMemberId Long memberId, @RequestParam(required = false) Long cursor) {
		return notificationService.find(memberId, cursor);
	}

}
