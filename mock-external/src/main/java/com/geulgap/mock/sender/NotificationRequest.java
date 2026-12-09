package com.geulgap.mock.sender;

// 본문을 검증하지 않는다. 칸은 판매 알림을 만드는 쪽이 정하면서 바꿀 수 있다.
record NotificationRequest(Long recipientId, String message) {
}
