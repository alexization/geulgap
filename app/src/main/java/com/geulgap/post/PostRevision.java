package com.geulgap.post;

import java.io.Serializable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;

// 구매가 일어난 시점의 글 제목과 본문의 사본. 넣기는 PostRevisionRepository.insertIfAbsent로만 한다.
@Entity
@IdClass(PostRevision.Key.class)
class PostRevision {

	@Id
	private Long postId;

	@Id
	private Long revision;

	private String title;

	@Column(columnDefinition = "MEDIUMTEXT")
	private String body;

	protected PostRevision() {
	}

	Long getPostId() {
		return postId;
	}

	String getTitle() {
		return title;
	}

	String getBody() {
		return body;
	}

	record Key(Long postId, Long revision) implements Serializable {
	}

}
