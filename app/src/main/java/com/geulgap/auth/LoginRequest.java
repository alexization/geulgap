package com.geulgap.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

record LoginRequest(
	@Schema(description = "이메일. 대소문자를 구분하지 않는다", example = "reader@example.com")
	@NotBlank
	String email,

	@Schema(description = "비밀번호", example = "password1")
	@NotNull
	String password) {
}
