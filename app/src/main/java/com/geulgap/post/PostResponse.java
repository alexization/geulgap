package com.geulgap.post;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

record PostResponse(
	@Schema(description = "글 id")
	Long id,

	@Schema(description = "글이 속한 채널의 id")
	Long channelId,

	@Schema(description = "제목")
	String title,

	@Schema(description = "가격(포인트). 0이면 무료 글")
	long price,

	@Schema(description = "본문. 이 요청이 본문을 볼 수 없으면(유료 글이고 그 글의 창작자도 아니고 열람 권한도 없음) null이다. 본문은 1자 이상이라 null은 가려진 경우뿐이다",
			nullable = true)
	String body,

	@Schema(description = "작성 시각(UTC)")
	Instant createdAt) {

	// 채널을 읽으므로 트랜잭션 안에서 부른다.
	static PostResponse of(Post post, boolean bodyVisible) {
		return new PostResponse(post.getId(), post.getChannel().getId(), post.getTitle(), post.getPrice(),
				bodyVisible ? post.getBody() : null, post.getCreatedAt());
	}

}
