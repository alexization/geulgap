package com.geulgap.mock.pg;

import java.time.Instant;

// 승인 응답과 조회 응답의 본문이기도 하다. 한번 만들면 바뀌지 않는다.
record Payment(String orderId, long amount, PaymentStatus status, Instant approvedAt) {
}
