package com.geulgap.stats;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

// 글 하나가 팔린 누적 건수와 금액. 줄은 PostSalesStatRepository.increment가 첫 구매 때 만든다.
@Entity
class PostSalesStat {

	@Id
	private Long postId;

	private Long creatorId;

	private long purchaseCount;

	private long amount;

	protected PostSalesStat() {
	}

	Long getPostId() {
		return postId;
	}

	long getPurchaseCount() {
		return purchaseCount;
	}

	long getAmount() {
		return amount;
	}

}
