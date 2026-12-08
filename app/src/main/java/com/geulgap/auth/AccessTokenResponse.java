package com.geulgap.auth;

import io.swagger.v3.oas.annotations.media.Schema;

record AccessTokenResponse(
	@Schema(description = "access token(JWT). Authorization: Bearer 헤더에 싣는다. 발급 뒤 24시간 유효하다")
	String accessToken) {
}
