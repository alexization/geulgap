package com.geulgap.post;

import io.swagger.v3.oas.annotations.media.Schema;

record OwnedCopyResponse(
	@Schema(description = "글 id")
	Long postId,

	@Schema(description = "소장본의 제목. 그 글의 가장 새 판의 제목이다")
	String title,

	@Schema(description = "소장본의 본문. 그 글의 가장 새 판의 본문이다")
	String body) {

	static OwnedCopyResponse of(PostRevision postRevision) {
		return new OwnedCopyResponse(postRevision.getPostId(), postRevision.getTitle(), postRevision.getBody());
	}

}
