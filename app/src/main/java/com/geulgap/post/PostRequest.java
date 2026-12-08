package com.geulgap.post;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

// 작성과 수정이 같이 쓴다. 채널 id는 받지 않고 서버가 요청한 회원의 채널을 찾는다.
// 글자 수는 @Size대로 UTF-16 단위로 세서 이모지 하나가 2자다. 공백만 있는 제목과 본문은 받지 않는다.
record PostRequest(
	@Schema(description = "제목. 1~100자", example = "첫 글")
	@NotBlank @Size(max = 100)
	String title,

	@Schema(description = "본문. 1~20,000자", example = "본문입니다")
	@NotBlank @Size(max = 20_000)
	String body,

	@Schema(description = "가격(포인트). 0(무료)이거나 100~100,000의 100 단위", example = "500")
	@NotNull @Price
	Long price) {
}
