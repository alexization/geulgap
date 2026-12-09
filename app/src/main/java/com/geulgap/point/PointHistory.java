package com.geulgap.point;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

// 넣기만 하고 고치지도 지우지도 않는다.
@Entity
class PointHistory {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long memberId;

	@Enumerated(EnumType.STRING)
	private PointHistoryType type;

	// 부호 있음. 충전은 양수, 구매는 음수다.
	private long amount;

	private long balanceAfter;

	// 원인의 id. type이 CHARGE면 충전의 id, PURCHASE면 구매의 id다.
	private Long sourceId;

	private Instant createdAt;

	protected PointHistory() {
	}

	PointHistory(Long memberId, PointHistoryType type, long amount, long balanceAfter, Long sourceId) {
		this.memberId = memberId;
		this.type = type;
		this.amount = amount;
		this.balanceAfter = balanceAfter;
		this.sourceId = sourceId;
		this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
	}

	Long getId() {
		return id;
	}

	PointHistoryType getType() {
		return type;
	}

	long getAmount() {
		return amount;
	}

	long getBalanceAfter() {
		return balanceAfter;
	}

	Instant getCreatedAt() {
		return createdAt;
	}

}
