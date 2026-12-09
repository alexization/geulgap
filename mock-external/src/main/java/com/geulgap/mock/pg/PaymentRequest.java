package com.geulgap.mock.pg;

// 칸이 빠진 것을 가리려고 amount를 Long으로 받는다.
record PaymentRequest(String orderId, Long amount) {
}
