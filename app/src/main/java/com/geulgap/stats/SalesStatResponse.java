package com.geulgap.stats;

import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Limit;

import io.swagger.v3.oas.annotations.media.Schema;

record SalesStatResponse(
	@Schema(description = "요청한 창작자의 글 전체가 팔린 누적 건수. 삭제된 글의 것도 들어 있다. 페이지마다 같은 값이 온다")
	long count,

	@Schema(description = "요청한 창작자의 글 전체가 팔린 누적 금액(포인트). 구매 시점의 가격을 더한 것이고 삭제된 글의 것도 들어 있다. 페이지마다 같은 값이 온다")
	long amount,

	@Schema(description = "글별 통계. 한 번이라도 팔린 글만 있고, 글 id 내림차순으로 최대 20개다")
	List<PostSalesStatItem> posts,

	@Schema(description = "다음 페이지를 받을 때 cursor로 보낼 값(이 페이지의 마지막 항목의 postId). 다음 페이지가 없으면 null이다",
			nullable = true)
	Long nextCursor) {

	static final int PAGE_SIZE = 20;

	// 목록 쿼리는 이만큼 읽는다. 하나 더 왔으면 다음 페이지가 있고, page가 그 하나를 버린다.
	static final Limit QUERY_LIMIT = Limit.of(PAGE_SIZE + 1);

	// QUERY_LIMIT으로 읽은 글별 통계 중 이 페이지에 들어갈 것.
	static List<PostSalesStat> page(List<PostSalesStat> rows) {
		return rows.size() > PAGE_SIZE ? rows.subList(0, PAGE_SIZE) : rows;
	}

	// rows는 QUERY_LIMIT으로 읽은 글별 통계, titles는 page(rows)의 글 제목을 글 id로 찾게 놓은 것이다.
	static SalesStatResponse of(long count, long amount, List<PostSalesStat> rows, Map<Long, String> titles) {
		List<PostSalesStat> page = page(rows);
		return new SalesStatResponse(count, amount,
				page.stream().map(s -> PostSalesStatItem.of(s, titles.get(s.getPostId()))).toList(),
				rows.size() > PAGE_SIZE ? page.getLast().getPostId() : null);
	}

	record PostSalesStatItem(
		@Schema(description = "글 id. 목록의 정렬 기준이고 커서의 재료다")
		Long postId,

		@Schema(description = "글의 지금 제목. 삭제된 글도 제목이 온다")
		String title,

		@Schema(description = "그 글이 팔린 누적 건수")
		long count,

		@Schema(description = "그 글이 팔린 누적 금액(포인트). 구매 시점의 가격을 더한 것이다")
		long amount) {

		static PostSalesStatItem of(PostSalesStat stat, String title) {
			return new PostSalesStatItem(stat.getPostId(), title, stat.getPurchaseCount(), stat.getAmount());
		}

	}

}
