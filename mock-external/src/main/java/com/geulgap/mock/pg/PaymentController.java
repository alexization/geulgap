package com.geulgap.mock.pg;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.mock.behavior.Behavior;
import com.geulgap.mock.behavior.CurrentBehavior;

@RestController
class PaymentController {

	// 주문번호 → 결제. 재시작하면 사라진다.
	private final Map<String, Payment> payments = new ConcurrentHashMap<>();

	private final CurrentBehavior behavior;

	PaymentController(CurrentBehavior behavior) {
		this.behavior = behavior;
	}

	@PostMapping("/pg/payments")
	Payment approve(@RequestBody PaymentRequest request) throws InterruptedException {
		if (request.orderId() == null || request.orderId().isBlank() || request.amount() == null
				|| request.amount() <= 0) {
			throw new ErrorResponseException(HttpStatus.BAD_REQUEST);
		}
		Behavior.Pg pg = behavior.get().pg();
		// 오류는 결제를 건드리기 전에 판정한다. 그래야 500 뒤의 재시도가 새 요청처럼 처리된다.
		if (hits(pg.errorRate())) {
			throw new ErrorResponseException(HttpStatus.INTERNAL_SERVER_ERROR);
		}
		// "없으면 넣는다"를 한 동작으로 해야 동시에 온 요청이 승인 시각이 다른 결제를 각자 만들지 않는다.
		Payment payment = payments.computeIfAbsent(request.orderId(),
				orderId -> hits(pg.declineRate())
						? new Payment(orderId, request.amount(), PaymentStatus.DECLINED, null)
						: new Payment(orderId, request.amount(), PaymentStatus.APPROVED, Instant.now()));
		if (payment.amount() != request.amount()) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		// 기록한 뒤에 기다려야 "승인하고 응답은 늦게"가 된다. 기다리는 동안의 조회는 이미 결제를 본다.
		Thread.sleep(pg.delayMs());
		return payment;
	}

	// 0 이상 1 미만의 난수라서 비율 0은 절대 걸리지 않고 1은 항상 걸린다.
	private static boolean hits(double rate) {
		return ThreadLocalRandom.current().nextDouble() < rate;
	}

	@GetMapping("/pg/payments/{orderId}")
	Payment find(@PathVariable String orderId) {
		return Optional.ofNullable(payments.get(orderId))
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

}
