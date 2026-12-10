package com.geulgap.notification;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

	private final NotificationRepository notifications;

	private final SenderClient senderClient;

	NotificationService(NotificationRepository notifications, SenderClient senderClient) {
		this.notifications = notifications;
		this.senderClient = senderClient;
	}

	// 구매만 부른다. 구매의 트랜잭션에 합류해서, 구매가 되돌려지면 알림도 같이 되돌려진다.
	// 발송이 실패하면 예외가 그대로 나가 구매까지 되돌려진다.
	@Transactional
	public void notifySale(long creatorId, long purchaseId, String title, long price) {
		String message = "'%s' 글이 %d포인트에 구매됐습니다".formatted(title, price);
		notifications.save(new Notification(creatorId, purchaseId, message));
		senderClient.send(creatorId, message);
	}

	// 커서가 없는 첫 페이지는 커서가 가장 큰 수인 것으로 다뤄, 커서가 있을 때와 같은 쿼리를 쓴다.
	@Transactional(readOnly = true)
	NotificationListResponse find(long recipientId, Long cursor) {
		List<Notification> rows = notifications.findByRecipientIdAndIdLessThanOrderByIdDesc(
				recipientId, cursor == null ? Long.MAX_VALUE : cursor, NotificationListResponse.QUERY_LIMIT);
		return NotificationListResponse.of(rows);
	}

}
