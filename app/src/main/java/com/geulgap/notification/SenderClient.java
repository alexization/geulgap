package com.geulgap.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.reactive.function.client.WebClient;

@Component
class SenderClient {

	private static final Logger log = LoggerFactory.getLogger(SenderClient.class);

	private final WebClient webClient;

	SenderClient(WebClient.Builder builder, @Value("${geulgap.sender.base-url}") String baseUrl) {
		this.webClient = builder.baseUrl(baseUrl).build();
	}

	// 4xx와 5xx 응답, 연결 실패, 타임아웃이 모두 502다. MVC의 요청 스레드라 block()으로 기다려도 된다.
	// PgClient와 반대로 예외를 삼키지 않는다. 던져야 구매가 되돌아간다.
	// 재시도하지 않는다. 모의 발송은 받은 알림을 기억하지 않아서 다시 보내면 알림이 두 번 갈 수 있다.
	void send(long recipientId, String message) {
		try {
			webClient.post()
				.uri("/notifications/send")
				.bodyValue(new SendRequest(recipientId, message))
				.retrieve()
				.toBodilessEntity()
				.block();
		}
		catch (RuntimeException ex) {
			log.warn("판매 알림 발송이 실패했다. recipientId={}", recipientId, ex);
			throw new ErrorResponseException(HttpStatus.BAD_GATEWAY, ex);
		}
	}

	// 모의 발송 API의 모양이다. mock-external의 클래스를 쓰지 않는다(두 모듈은 서로 의존하지 않는다).
	record SendRequest(long recipientId, String message) {
	}

}
