package com.geulgap.stats;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

// 창작자의 글 전체가 팔린 누적 건수와 금액. 줄은 CreatorSalesStatRepository.increment가 첫 구매 때 만든다.
@Entity
class CreatorSalesStat {

	@Id
	private Long creatorId;

	private long purchaseCount;

	private long amount;

	protected CreatorSalesStat() {
	}

	long getPurchaseCount() {
		return purchaseCount;
	}

	long getAmount() {
		return amount;
	}

}
