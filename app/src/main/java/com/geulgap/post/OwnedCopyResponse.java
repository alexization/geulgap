package com.geulgap.post;

import java.time.Instant;

import com.geulgap.channel.AccessPeriod;

import io.swagger.v3.oas.annotations.media.Schema;

record OwnedCopyResponse(
	@Schema(description = "글 id")
	Long postId,

	@Schema(description = "판의 제목. 소장본이면 그 글의 가장 새 판, 구매본이면 요청한 독자가 산 시점의 판이다")
	String title,

	@Schema(description = "판의 본문. 소장본이면 그 글의 가장 새 판, 구매본이면 요청한 독자가 산 시점의 판이다")
	String body,

	@Schema(description = "그 구매에 적용되는 열람 기간. 채널의 지금 설정이 아니라 구매 시점의 값이다. PERMANENT(계속 제공) 또는 LIMITED(기간 한정)")
	AccessPeriod accessPeriod,

	@Schema(description = "소장본을 볼 수 있는 기간이 끝나는 시각. 이 시각부터 못 본다(410). 기간 한정으로 구매했고 글이 삭제됐을 때만 값이 있고(삭제 시각 + 14일), 그 밖에는 null이다",
			nullable = true)
	Instant expiresAt) {

	static OwnedCopyResponse of(PostRevision postRevision, AccessPeriod accessPeriod, Instant expiresAt) {
		return new OwnedCopyResponse(postRevision.getPostId(), postRevision.getTitle(), postRevision.getBody(),
				accessPeriod, expiresAt);
	}

}
