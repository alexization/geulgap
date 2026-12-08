package com.geulgap.post;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;

import io.swagger.v3.oas.annotations.media.Schema;

record PostListResponse(
	@Schema(description = "글 목록. id 내림차순(최신순)이고 최대 20개다")
	List<PostListItem> posts,

	@Schema(description = "다음 페이지를 받을 때 cursor로 보낼 값(이 페이지의 마지막 글의 id). 다음 페이지가 없으면 null이다",
			nullable = true)
	Long nextCursor) {

	static final int PAGE_SIZE = 20;

	// 목록 쿼리는 이만큼 읽는다. 하나 더 왔으면 다음 페이지가 있고, of가 그 하나를 버린다.
	static final Limit QUERY_LIMIT = Limit.of(PAGE_SIZE + 1);

	// QUERY_LIMIT으로 읽은 글을 받는다. 채널을 읽으므로 트랜잭션 안에서 부른다.
	static PostListResponse of(List<Post> rows) {
		boolean hasNext = rows.size() > PAGE_SIZE;
		List<Post> page = hasNext ? rows.subList(0, PAGE_SIZE) : rows;
		return new PostListResponse(page.stream().map(PostListItem::of).toList(),
				hasNext ? page.getLast().getId() : null);
	}

	// 상세 응답과 달리 본문이 없다. 본문은 무료 글이어도 상세에서 본다.
	record PostListItem(
		@Schema(description = "글 id")
		Long id,

		@Schema(description = "글이 속한 채널의 id")
		Long channelId,

		@Schema(description = "글이 속한 채널의 이름. 조회 시점의 이름이다")
		String channelName,

		@Schema(description = "제목")
		String title,

		@Schema(description = "가격(포인트). 0이면 무료 글")
		long price,

		@Schema(description = "작성 시각(UTC)")
		Instant createdAt) {

		// 채널은 지연 로딩이라 getName()이 채널마다 쿼리를 하나씩 낸다(N+1).
		static PostListItem of(Post post) {
			return new PostListItem(post.getId(), post.getChannel().getId(), post.getChannel().getName(),
					post.getTitle(), post.getPrice(), post.getCreatedAt());
		}

	}

}
