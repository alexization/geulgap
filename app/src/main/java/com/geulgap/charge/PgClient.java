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

	// 주문번호로 결제를 묻는다. 예외를 밖으로 던지지 않는다. 승인, 거절, 결제 없음(404)이 아니면 모름이다.
	// 재시도하지 않는다: 복구 작업의 다음 바퀴가 재시도다.
	Lookup lookup(long chargeId, long amount) {
		Payment payment;
		try {
			payment = webClient.get()
				.uri("/pg/payments/{orderId}", String.valueOf(chargeId))
				.retrieve()
				.bodyToMono(Payment.class)
				.block();
		}
		catch (WebClientResponseException.NotFound ex) {
			return Lookup.NOT_FOUND;
		}
		catch (RuntimeException ex) {
			if (ex instanceof WebClientResponseException response && response.getStatusCode().is4xxClientError()) {
				log.error("PG가 조회를 4xx로 거부했다. chargeId={}", chargeId, ex);
			}
			else {
				log.warn("PG 조회의 결과를 모른다. chargeId={}", chargeId, ex);
			}
			return Lookup.UNKNOWN;
		}
		if (payment == null || payment.status() == null) {
			log.warn("PG 조회의 본문에 결제의 상태가 없다. chargeId={}", chargeId);
			return Lookup.UNKNOWN;
		}
		// app의 DB만 비우고 모의 PG를 그대로 두면 새 충전의 id가 옛 결제의 주문번호와 겹친다. 금액이 다르면 남의 결제다.
		if (payment.amount() != amount) {
			log.error("PG 결제의 금액이 충전과 다르다. chargeId={}, 충전={}, 결제={}", chargeId, amount, payment.amount());
			return Lookup.UNKNOWN;
		}
		return payment.status() == PaymentStatus.APPROVED ? Lookup.APPROVED : Lookup.DECLINED;
	}

	// 허용 목록이다: 연결 실패와 5xx만 다시 보낸다. 응답 타임아웃과 4xx는 보내지 않는다.
	// 5xx는 PG에 닿은 요청이지만, 모의 PG가 같은 주문번호를 한 번만 승인하므로 다시 보내도 두 번 결제되지 않는다.
	private static boolean isRetryable(Throwable ex) {
		return ex instanceof WebClientRequestException && ex.getCause() instanceof ConnectException
				|| ex instanceof WebClientResponseException response && response.getStatusCode().is5xxServerError();
	}

	enum Lookup {

		APPROVED, DECLINED, NOT_FOUND, UNKNOWN

	}

	// 모의 PG API의 모양이다. mock-external의 클래스를 쓰지 않는다(두 모듈은 서로 의존하지 않는다).
	record PaymentRequest(String orderId, long amount) {
	}

	record Payment(String orderId, long amount, PaymentStatus status, Instant approvedAt) {
	}

}
