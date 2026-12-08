package com.geulgap.channel;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

@Service
class ChannelService {

	private final ChannelRepository channels;

	ChannelService(ChannelRepository channels) {
		this.channels = channels;
	}

	// 이미 채널이 있는지 미리 조회하지 않는다. creator_id 유일 제약 위반(DataIntegrityViolationException)이 그대로 올라간다.
	@Transactional
	Channel open(long creatorId, String name, AccessPeriod accessPeriod) {
		return channels.save(new Channel(creatorId, name, accessPeriod));
	}

	@Transactional(readOnly = true)
	Channel find(long id) {
		return channels.findById(id).orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

	@Transactional
	Channel update(long memberId, long id, String name, AccessPeriod accessPeriod) {
		Channel channel = find(id);
		if (!channel.getCreatorId().equals(memberId)) {
			throw new ErrorResponseException(HttpStatus.FORBIDDEN);
		}
		channel.update(name, accessPeriod);
		return channel;
	}

}
