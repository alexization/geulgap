package com.geulgap.channel;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 개설과 수정이 같이 쓴다. 수정은 통째로 바꾸므로 열람 기간을 빼고 보내면 PERMANENT가 된다.
record ChannelRequest(
	@Schema(description = "채널 이름. 2~30자", example = "글쓴이의 채널")
	@NotBlank @Size(min = 2, max = 30)
	String name,

	@Schema(description = "열람 기간. 글이 삭제된 뒤 구매한 독자가 소장본을 볼 수 있는 기간이다. PERMANENT(계속 제공) 또는 LIMITED(기간 한정). 안 보내면 PERMANENT",
			defaultValue = "PERMANENT")
	AccessPeriod accessPeriod) {

	ChannelRequest {
		if (accessPeriod == null) {
			accessPeriod = AccessPeriod.PERMANENT;
		}
	}

}
