package com.geulgap.post;

// 구매가 글에서 읽는 것. 창작자는 구매 시점에 그 글의 채널을 가진 회원이다. 제목은 판매 알림의 문장에 들어간다.
public record PostForPurchase(long price, long creatorId, String title) {
}
