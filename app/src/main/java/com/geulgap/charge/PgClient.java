package com.geulgap.charge;

import java.net.ConnectException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import reactor.util.retry.Retry;

@Component
class PgClient {

	private static final Logger log = LoggerFactory.getLogger(PgClient.class);

	private static final int MAX_RETRIES = 2;

	private static final Duration RETRY_INTERVAL = Duration.ofMillis(100);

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
				.retryWhen(Retry.fixedDelay(MAX_RETRIES, RETRY_INTERVAL).filter(PgClient::isRetryable))
				.blockOptional()
				.map(Payment::status);
		}
		catch (RuntimeException ex) {
			if (ex instanceof WebClientResponseException response && response.getStatusCode().is4xxClientError()) {
				// 우리가 요청을 잘못 만들었다는 뜻이라 app의 버그다.
				log.error("PG가 승인 요청을 4xx로 거부했다. chargeId={}", chargeId, ex);
			}
			else {
				log.warn("PG 승인 요청의 결과를 모른다. chargeId={}", chargeId, ex);
			}
			return Optional.empty();
		}
	}

	// 허용 목록이다: 연결 실패와 5xx만 다시 보낸다. 응답 타임아웃과 4xx는 보내지 않는다.
	// 5xx는 PG에 닿은 요청이지만, 모의 PG가 같은 주문번호를 한 번만 승인하므로 다시 보내도 두 번 결제되지 않는다.
	private static boolean isRetryable(Throwable ex) {
		return ex instanceof WebClientRequestException && ex.getCause() instanceof ConnectException
				|| ex instanceof WebClientResponseException response && response.getStatusCode().is5xxServerError();
	}

	// 모의 PG API의 모양이다. mock-external의 클래스를 쓰지 않는다(두 모듈은 서로 의존하지 않는다).
	record PaymentRequest(String orderId, long amount) {
	}

	record Payment(String orderId, long amount, PaymentStatus status, Instant approvedAt) {
	}

}
