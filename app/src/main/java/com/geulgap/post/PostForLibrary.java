package com.geulgap.post;

import java.time.Instant;

import com.geulgap.channel.AccessPeriod;

// 보관함이 글에서 읽는 것. 제목은 소장본(가장 새 판)의 것이고 채널 이름은 지금 것이다.
// 열람 기간은 구매 시점의 값이고, 기간이 끝나는 시각은 기간 한정으로 샀고 글이 삭제됐을 때만 있다(그 밖에는 null).
public record PostForLibrary(long postId, String title, long channelId, String channelName, AccessPeriod accessPeriod,
		Instant expiresAt) {
}
