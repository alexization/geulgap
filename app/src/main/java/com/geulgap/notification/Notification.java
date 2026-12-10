package com.geulgap.notification;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
class Notification {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long recipientId;

	private Long purchaseId;

	// 구매 시점의 글 제목과 가격으로 만든 문장. 글이 뒤에 바뀌어도 그대로다.
	private String message;

	private Instant createdAt;

	protected Notification() {
	}

	Notification(Long recipientId, Long purchaseId, String message) {
		this.recipientId = recipientId;
		this.purchaseId = purchaseId;
		this.message = message;
		// DATETIME(6)에 저장되는 정밀도로 맞춰, 응답과 뒤의 조회가 같은 시각을 준다.
		this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
	}

	Long getId() {
		return id;
	}

	Long getPurchaseId() {
		return purchaseId;
	}

	String getMessage() {
		return message;
	}

	Instant getCreatedAt() {
		return createdAt;
	}

}
