package com.geulgap.mock.pg;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PaymentController {

	// 주문번호 → 결제. 재시작하면 사라진다.
	private final Map<String, Payment> payments = new ConcurrentHashMap<>();

	@PostMapping("/pg/payments")
	Payment approve(@RequestBody PaymentRequest request) {
		if (request.orderId() == null || request.orderId().isBlank() || request.amount() == null
				|| request.amount() <= 0) {
			throw new ErrorResponseException(HttpStatus.BAD_REQUEST);
		}
		// "없으면 넣는다"를 한 동작으로 해야 동시에 온 요청이 승인 시각이 다른 결제를 각자 만들지 않는다.
		Payment payment = payments.computeIfAbsent(request.orderId(),
				orderId -> new Payment(orderId, request.amount(), PaymentStatus.APPROVED, Instant.now()));
		if (payment.amount() != request.amount()) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		return payment;
	}

	@GetMapping("/pg/payments/{orderId}")
	Payment find(@PathVariable String orderId) {
		return Optional.ofNullable(payments.get(orderId))
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

}
