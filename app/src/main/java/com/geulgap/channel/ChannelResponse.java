package com.geulgap.channel;

import io.swagger.v3.oas.annotations.media.Schema;

record ChannelResponse(
	@Schema(description = "채널 id")
	Long id,

	@Schema(description = "채널 이름")
	String name,

	@Schema(description = "열람 기간. PERMANENT(계속 제공) 또는 LIMITED(기간 한정)")
	AccessPeriod accessPeriod) {

	static ChannelResponse from(Channel channel) {
		return new ChannelResponse(channel.getId(), channel.getName(), channel.getAccessPeriod());
	}

}
