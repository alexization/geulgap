package com.geulgap.member;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

record SignUpRequest(
	@Schema(description = "이메일. 소문자로 바뀌어 저장된다", example = "reader@example.com")
	@NotBlank @Email @Size(max = 255)
	String email,

	@Schema(description = "비밀번호. 8자 이상, UTF-8로 72바이트 이하", example = "password1")
	@NotNull @Size(min = 8)
	String password,

	@Schema(description = "닉네임. 2~20자", example = "글쓴이")
	@NotBlank @Size(min = 2, max = 20)
	String nickname) {
}
