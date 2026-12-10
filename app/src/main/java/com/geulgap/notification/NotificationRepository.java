package com.geulgap.notification;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

interface NotificationRepository extends JpaRepository<Notification, Long> {

	// 알림 목록의 keyset 목록. 이 회원이 받은 알림만 읽으므로 남의 알림 id도 그냥 경계다.
	List<Notification> findByRecipientIdAndIdLessThanOrderByIdDesc(long recipientId, long cursor, Limit limit);

}
