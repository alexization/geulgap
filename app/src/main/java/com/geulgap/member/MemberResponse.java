package com.geulgap.member;

import io.swagger.v3.oas.annotations.media.Schema;

record MemberResponse(
	@Schema(description = "회원 id")
	Long id,

	@Schema(description = "이메일(소문자)")
	String email,

	@Schema(description = "닉네임")
	String nickname) {

	static MemberResponse from(Member member) {
		return new MemberResponse(member.getId(), member.getEmail(), member.getNickname());
	}

}
