package com.geulgap.charge;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

// 주문번호는 id의 문자열이다.
@Entity
class Charge {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long memberId;

	private long amount;

	@Enumerated(EnumType.STRING)
	private ChargeStatus status;

	private String idempotencyKey;

	private Instant createdAt;

	protected Charge() {
	}

	Charge(Long memberId, long amount, String idempotencyKey) {
		this.memberId = memberId;
		this.amount = amount;
		this.status = ChargeStatus.PENDING;
		this.idempotencyKey = idempotencyKey;
		// DATETIME(6)에 저장되는 정밀도로 맞춰, 응답과 뒤의 조회가 같은 시각을 준다.
		this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
	}

	void complete() {
		this.status = ChargeStatus.COMPLETED;
	}

	void fail() {
		this.status = ChargeStatus.FAILED;
	}

	Long getId() {
		return id;
	}

	Long getMemberId() {
		return memberId;
	}

	long getAmount() {
		return amount;
	}

	ChargeStatus getStatus() {
		return status;
	}

	Instant getCreatedAt() {
		return createdAt;
	}

}
