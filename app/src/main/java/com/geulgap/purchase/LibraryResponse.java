package com.geulgap.purchase;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Limit;

import com.geulgap.channel.AccessPeriod;
import com.geulgap.post.PostForLibrary;

import io.swagger.v3.oas.annotations.media.Schema;

record LibraryResponse(
	@Schema(description = "보관함의 항목. 구매 id 내림차순(최근에 구매한 순서)이고 최대 20개다")
	List<LibraryItem> items,

	@Schema(description = "다음 페이지를 받을 때 cursor로 보낼 값(이 페이지의 마지막 항목의 purchaseId). 다음 페이지가 없으면 null이다",
			nullable = true)
	Long nextCursor) {

	static final int PAGE_SIZE = 20;

	// 목록 쿼리는 이만큼 읽는다. 하나 더 왔으면 다음 페이지가 있고, page가 그 하나를 버린다.
	static final Limit QUERY_LIMIT = Limit.of(PAGE_SIZE + 1);

	// QUERY_LIMIT으로 읽은 구매 중 이 페이지에 들어갈 것.
	static List<Purchase> page(List<Purchase> rows) {
		return rows.size() > PAGE_SIZE ? rows.subList(0, PAGE_SIZE) : rows;
	}

	// rows는 QUERY_LIMIT으로 읽은 구매, posts는 page(rows)의 글 정보를 글 id로 찾게 놓은 것이다. 항목은 구매의 순서다.
	static LibraryResponse of(List<Purchase> rows, Map<Long, PostForLibrary> posts) {
		List<Purchase> page = page(rows);
		return new LibraryResponse(page.stream().map(p -> LibraryItem.of(p, posts.get(p.getPostId()))).toList(),
				rows.size() > PAGE_SIZE ? page.getLast().getId() : null);
	}

	record LibraryItem(
		@Schema(description = "구매 id. 목록의 정렬 기준이고 커서의 재료다")
		Long purchaseId,

		@Schema(description = "산 글의 id. 소장본은 GET /posts/{postId}/owned-copy다")
		Long postId,

		@Schema(description = "소장본의 제목(그 글의 가장 새 판의 제목). 글의 지금 제목과 다를 수 있다")
		String title,

		@Schema(description = "글이 속한 채널의 id")
		long channelId,

		@Schema(description = "글이 속한 채널의 이름. 조회 시점의 이름이다")
		String channelName,

		@Schema(description = "구매 시점의 가격(포인트). 글의 가격이 뒤에 바뀌어도 그대로다")
		long price,

		@Schema(description = "구매 시각(UTC). 구매 응답의 createdAt과 같은 값이다")
		Instant purchasedAt,

		@Schema(description = "그 구매에 적용되는 열람 기간. 채널의 지금 설정이 아니라 구매 시점의 값이다. PERMANENT(계속 제공) 또는 LIMITED(기간 한정)")
		AccessPeriod accessPeriod,

		@Schema(description = "소장본을 볼 수 있는 기간이 끝나는 시각. 이 시각부터 못 본다(410). 기간 한정으로 구매했고 글이 삭제됐을 때만 값이 있고(삭제 시각 + 14일), 그 밖에는 null이다",
				nullable = true)
		Instant expiresAt) {

		static LibraryItem of(Purchase purchase, PostForLibrary post) {
			return new LibraryItem(purchase.getId(), purchase.getPostId(), post.title(), post.channelId(),
					post.channelName(), purchase.getPrice(), purchase.getCreatedAt(), post.accessPeriod(),
					post.expiresAt());
		}

	}

}
