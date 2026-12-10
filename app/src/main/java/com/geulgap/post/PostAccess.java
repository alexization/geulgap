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

	// 산 판의 내용 번호. (postId, revision)이 판을 가리킨다.
	private long revision;

	protected PostAccess() {
	}

	PostAccess(Long readerId, Long postId, long revision) {
		this.readerId = readerId;
		this.postId = postId;
		this.revision = revision;
	}

	long getRevision() {
		return revision;
	}

}
