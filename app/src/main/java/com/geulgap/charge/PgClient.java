package com.geulgap.charge;

import java.time.Instant;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

@Component
class PgClient {

	private static final Logger log = LoggerFactory.getLogger(PgClient.class);

	private final WebClient webClient;

	PgClient(WebClient.Builder builder, @Value("${geulgap.pg.base-url}") String baseUrl) {
		this.webClient = builder.baseUrl(baseUrl).build();
	}

	// 승인이나 거절이 아닌 모든 경우(예외 포함)는 빈 값이다. 결과를 모르는 충전은 대기로 남는다.
	// MVC의 요청 스레드라 block()으로 기다려도 된다.
	Optional<PaymentStatus> approve(long chargeId, long amount) {
		try {
			return webClient.post()
				.uri("/pg/payments")
				.bodyValue(new PaymentRequest(String.valueOf(chargeId), amount))
				.retrieve()
				.bodyToMono(Payment.class)
				.blockOptional()
				.map(Payment::status);
		}
		catch (RuntimeException ex) {
			log.warn("PG 승인 요청의 결과를 모른다. chargeId={}", chargeId, ex);
			return Optional.empty();
		}
	}

	// 모의 PG API의 모양이다. mock-external의 클래스를 쓰지 않는다(두 모듈은 서로 의존하지 않는다).
	record PaymentRequest(String orderId, long amount) {
	}

	record Payment(String orderId, long amount, PaymentStatus status, Instant approvedAt) {
	}

}
