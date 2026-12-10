package com.geulgap.notification;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;

import io.swagger.v3.oas.annotations.media.Schema;

record NotificationListResponse(
	@Schema(description = "받은 판매 알림. 알림 id 내림차순(최근 순서)이고 최대 20개다")
	List<NotificationItem> notifications,

	@Schema(description = "다음 페이지를 받을 때 cursor로 보낼 값(이 페이지의 마지막 알림의 id). 다음 페이지가 없으면 null이다",
			nullable = true)
	Long nextCursor) {

	static final int PAGE_SIZE = 20;

	// 목록 쿼리는 이만큼 읽는다. 하나 더 왔으면 다음 페이지가 있고, of가 그 하나를 버린다.
	static final Limit QUERY_LIMIT = Limit.of(PAGE_SIZE + 1);

	static NotificationListResponse of(List<Notification> rows) {
		List<Notification> page = rows.size() > PAGE_SIZE ? rows.subList(0, PAGE_SIZE) : rows;
		return new NotificationListResponse(page.stream().map(NotificationItem::of).toList(),
				rows.size() > PAGE_SIZE ? page.getLast().getId() : null);
	}

	record NotificationItem(
		@Schema(description = "알림 id. 목록의 정렬 기준이고 커서의 재료다")
		Long id,

		@Schema(description = "알림의 문장. 구매 시점의 글 제목과 가격으로 만든 것이라 글 제목이 뒤에 바뀌어도 그대로다")
		String message,

		@Schema(description = "이 알림을 만든 구매의 id")
		Long purchaseId,

		@Schema(description = "알림을 만든 시각(UTC)")
		Instant createdAt) {

		static NotificationItem of(Notification notification) {
			return new NotificationItem(notification.getId(), notification.getMessage(), notification.getPurchaseId(),
					notification.getCreatedAt());
		}

	}

}
