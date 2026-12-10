package com.geulgap.stats;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geulgap.post.PostService;

@Service
public class SalesStatService {

	private final PostSalesStatRepository postStats;

	private final CreatorSalesStatRepository creatorStats;

	private final PostService postService;

	SalesStatService(PostSalesStatRepository postStats, CreatorSalesStatRepository creatorStats,
			PostService postService) {
		this.postStats = postStats;
		this.creatorStats = creatorStats;
		this.postService = postService;
	}

	// 구매만 부른다. 구매의 트랜잭션에 합류해서, 구매가 되돌려지면 통계도 같이 되돌려진다.
	// 글별 통계를 먼저, 창작자별 통계를 뒤에 올린다. 모든 구매가 같은 순서로 잠가서 두 구매가 서로의 줄을 기다리며 멈추지 않는다.
	@Transactional
	public void record(long postId, long creatorId, long price) {
		postStats.increment(postId, creatorId, price);
		creatorStats.increment(creatorId, price);
	}

	// 한 번도 팔지 않은 회원은 통계 줄이 없어 0, 0이다.
	// 커서가 없는 첫 페이지는 커서가 가장 큰 수인 것으로 다뤄, 커서가 있을 때와 같은 쿼리를 쓴다.
	@Transactional(readOnly = true)
	SalesStatResponse find(long creatorId, Long cursor) {
		CreatorSalesStat total = creatorStats.findById(creatorId).orElse(null);
		List<PostSalesStat> rows = postStats.findByCreatorIdAndPostIdLessThanOrderByPostIdDesc(
				creatorId, cursor == null ? Long.MAX_VALUE : cursor, SalesStatResponse.QUERY_LIMIT);
		List<PostSalesStat> page = SalesStatResponse.page(rows);
		// 글별 통계가 없으면 제목을 묻지 않는다.
		Map<Long, String> titles = page.isEmpty() ? Map.of()
				: postService.findTitles(page.stream().map(PostSalesStat::getPostId).toList());
		return SalesStatResponse.of(total == null ? 0 : total.getPurchaseCount(),
				total == null ? 0 : total.getAmount(), rows, titles);
	}

}
