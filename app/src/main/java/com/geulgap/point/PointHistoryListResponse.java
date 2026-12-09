package com.geulgap.point;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;

import io.swagger.v3.oas.annotations.media.Schema;

record PointHistoryListResponse(
	@Schema(description = "포인트 내역. id 내림차순(최신순)이고 최대 20개다")
	List<PointHistoryItem> histories,

	@Schema(description = "다음 페이지를 받을 때 cursor로 보낼 값(이 페이지의 마지막 포인트 내역의 id). 다음 페이지가 없으면 null이다",
			nullable = true)
	Long nextCursor) {

	static final int PAGE_SIZE = 20;

	// 목록 쿼리는 이만큼 읽는다. 하나 더 왔으면 다음 페이지가 있고, of가 그 하나를 버린다.
	static final Limit QUERY_LIMIT = Limit.of(PAGE_SIZE + 1);

	static PointHistoryListResponse of(List<PointHistory> rows) {
		boolean hasNext = rows.size() > PAGE_SIZE;
		List<PointHistory> page = hasNext ? rows.subList(0, PAGE_SIZE) : rows;
		return new PointHistoryListResponse(page.stream().map(PointHistoryItem::of).toList(),
				hasNext ? page.getLast().getId() : null);
	}

	record PointHistoryItem(
		@Schema(description = "포인트 내역 id")
		Long id,

		@Schema(description = "종류. CHARGE(충전), PURCHASE(구매)")
		PointHistoryType type,

		@Schema(description = "바뀐 포인트. 부호가 있고 충전은 양수, 구매는 음수다")
		long amount,

		@Schema(description = "이 줄이 반영된 뒤의 잔액")
		long balanceAfter,

		@Schema(description = "기록한 시각(UTC)")
		Instant createdAt) {

		static PointHistoryItem of(PointHistory history) {
			return new PointHistoryItem(history.getId(), history.getType(), history.getAmount(),
					history.getBalanceAfter(), history.getCreatedAt());
		}

	}

}
