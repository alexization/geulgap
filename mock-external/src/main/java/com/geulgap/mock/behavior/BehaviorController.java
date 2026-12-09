package com.geulgap.mock.behavior;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class BehaviorController {

	private final CurrentBehavior current;

	BehaviorController(CurrentBehavior current) {
		this.current = current;
	}

	@PutMapping("/behavior")
	Behavior replace(@RequestBody Behavior behavior) {
		Behavior.Pg pg = behavior.pg();
		Behavior.Sender sender = behavior.sender();
		if (pg.delayMs() < 0 || !isRate(pg.errorRate()) || !isRate(pg.declineRate()) || sender.delayMs() < 0
				|| !isRate(sender.errorRate())) {
			throw new ErrorResponseException(HttpStatus.BAD_REQUEST);
		}
		current.replace(behavior);
		return behavior;
	}

	private static boolean isRate(double value) {
		return value >= 0 && value <= 1;
	}

}
