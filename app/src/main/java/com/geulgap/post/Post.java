package com.geulgap.post;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.geulgap.channel.Channel;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;

@Entity
class Post {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// 글의 창작자는 이 채널의 창작자다. 글에 회원 id를 따로 두지 않는다.
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Channel channel;

	private String title;

	@Column(columnDefinition = "MEDIUMTEXT")
	private String body;

	private long price;

	// 제목이나 본문이 바뀌는 수정마다 1씩 오른다. 구매는 이 번호의 판을 가리킨다.
	private long revision = 1;

	private Instant createdAt;

	private Instant deletedAt;

	protected Post() {
	}

	Post(Channel channel, String title, String body, long price) {
		this.channel = channel;
		this.title = title;
		this.body = body;
		this.price = price;
		// DATETIME(6)에 저장되는 정밀도로 맞춰, 작성 응답과 뒤의 조회가 같은 시각을 준다.
		this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
	}

	void update(String title, String body, long price) {
		if (!this.title.equals(title) || !this.body.equals(body)) {
			revision++;
		}
		this.title = title;
		this.body = body;
		this.price = price;
	}

	void delete() {
		this.deletedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
	}

	Long getId() {
		return id;
	}

	Channel getChannel() {
		return channel;
	}

	String getTitle() {
		return title;
	}

	String getBody() {
		return body;
	}

	long getPrice() {
		return price;
	}

	long getRevision() {
		return revision;
	}

	Instant getCreatedAt() {
		return createdAt;
	}

	Instant getDeletedAt() {
		return deletedAt;
	}

}
