package com.geulgap.post;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
class PostAccess {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long readerId;

	private Long postId;

	protected PostAccess() {
	}

	PostAccess(Long readerId, Long postId) {
		this.readerId = readerId;
		this.postId = postId;
	}

}
