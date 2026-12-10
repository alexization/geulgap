package com.geulgap.post;

import io.swagger.v3.oas.annotations.media.Schema;

record OwnedCopyResponse(
	@Schema(description = "글 id")
	Long postId,

	@Schema(description = "판의 제목. 소장본이면 그 글의 가장 새 판, 구매본이면 요청한 독자가 산 시점의 판이다")
	String title,

	@Schema(description = "판의 본문. 소장본이면 그 글의 가장 새 판, 구매본이면 요청한 독자가 산 시점의 판이다")
	String body) {

	static OwnedCopyResponse of(PostRevision postRevision) {
		return new OwnedCopyResponse(postRevision.getPostId(), postRevision.getTitle(), postRevision.getBody());
	}

}
