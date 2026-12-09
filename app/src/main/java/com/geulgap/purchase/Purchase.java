package com.geulgap.purchase;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
class Purchase {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long readerId;

	private Long postId;

	// 구매 시점의 가격. 글의 가격이 뒤에 바뀌어도 그대로다.
	private long price;

	private Long creatorId;

	private Instant createdAt;

	protected Purchase() {
	}

	Purchase(Long readerId, Long postId, long price, Long creatorId) {
		this.readerId = readerId;
		this.postId = postId;
		this.price = price;
		this.creatorId = creatorId;
		// DATETIME(6)에 저장되는 정밀도로 맞춰, 응답과 뒤의 조회가 같은 시각을 준다.
		this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
	}

	Long getId() {
		return id;
	}

	Long getPostId() {
		return postId;
	}

	long getPrice() {
		return price;
	}

	Instant getCreatedAt() {
		return createdAt;
	}

}
