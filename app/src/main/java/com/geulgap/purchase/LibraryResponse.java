package com.geulgap.purchase;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;

import io.swagger.v3.oas.annotations.media.Schema;

record LibraryResponse(
	@Schema(description = "보관함의 항목. 구매 id 내림차순(최근에 구매한 순서)이고 최대 20개다")
	List<LibraryItem> items,

	@Schema(description = "다음 페이지를 받을 때 cursor로 보낼 값(이 페이지의 마지막 항목의 purchaseId). 다음 페이지가 없으면 null이다",
			nullable = true)
	Long nextCursor) {

	static final int PAGE_SIZE = 20;

	// 목록 쿼리는 이만큼 읽는다. 하나 더 왔으면 다음 페이지가 있고, of가 그 하나를 버린다.
	static final Limit QUERY_LIMIT = Limit.of(PAGE_SIZE + 1);

	// QUERY_LIMIT으로 읽은 구매를 받는다.
	static LibraryResponse of(List<Purchase> rows) {
		boolean hasNext = rows.size() > PAGE_SIZE;
		List<Purchase> page = hasNext ? rows.subList(0, PAGE_SIZE) : rows;
		return new LibraryResponse(page.stream().map(LibraryItem::of).toList(),
				hasNext ? page.getLast().getId() : null);
	}

	record LibraryItem(
		@Schema(description = "구매 id. 목록의 정렬 기준이고 커서의 재료다")
		Long purchaseId,

		@Schema(description = "산 글의 id. 소장본은 GET /posts/{postId}/owned-copy다")
		Long postId,

		@Schema(description = "구매 시점의 가격(포인트). 글의 가격이 뒤에 바뀌어도 그대로다")
		long price,

		@Schema(description = "구매 시각(UTC). 구매 응답의 createdAt과 같은 값이다")
		Instant purchasedAt) {

		static LibraryItem of(Purchase purchase) {
			return new LibraryItem(purchase.getId(), purchase.getPostId(), purchase.getPrice(), purchase.getCreatedAt());
		}

	}

}
