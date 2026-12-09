package com.geulgap.mock.sender;

import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.mock.behavior.Behavior;
import com.geulgap.mock.behavior.CurrentBehavior;

// 받은 알림을 기억하지 않는다. 같은 알림이 두 번 오면 로그도 두 번 남는다.
@RestController
class NotificationController {

	private static final Logger log = LoggerFactory.getLogger(NotificationController.class);

	private final CurrentBehavior behavior;

	NotificationController(CurrentBehavior behavior) {
		this.behavior = behavior;
	}

	@PostMapping("/notifications/send")
	void send(@RequestBody NotificationRequest request) throws InterruptedException {
		Behavior.Sender sender = behavior.get().sender();
		// 0 이상 1 미만의 난수라서 비율 0은 절대 걸리지 않고 1은 항상 걸린다.
		if (ThreadLocalRandom.current().nextDouble() < sender.errorRate()) {
			throw new ErrorResponseException(HttpStatus.INTERNAL_SERVER_ERROR);
		}
		log.info("판매 알림 recipientId={} message={}", request.recipientId(), request.message());
		Thread.sleep(sender.delayMs());
	}

}
