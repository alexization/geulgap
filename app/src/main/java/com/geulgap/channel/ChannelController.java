package com.geulgap.channel;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

import jakarta.validation.Valid;

@RestController
class ChannelController {

	private final ChannelService channelService;

	ChannelController(ChannelService channelService) {
		this.channelService = channelService;
	}

	@PostMapping("/channels")
	@ResponseStatus(HttpStatus.CREATED)
	ChannelResponse open(@CurrentMemberId Long memberId, @Valid @RequestBody ChannelRequest request) {
		try {
			return ChannelResponse.from(channelService.open(memberId, request.name(), request.accessPeriod()));
		}
		// 입력 검증을 지난 개설에서 걸리는 제약은 creator_id 유일과 member FK다. FK는 DB에 없는 회원의 토큰일 때만 걸린다.
		catch (DataIntegrityViolationException ex) {
			throw new ErrorResponseException(HttpStatus.CONFLICT, ex);
		}
	}

	@GetMapping("/channels/{id}")
	ChannelResponse find(@PathVariable long id) {
		return ChannelResponse.from(channelService.find(id));
	}

	@PutMapping("/channels/{id}")
	ChannelResponse update(@CurrentMemberId Long memberId, @PathVariable long id,
			@Valid @RequestBody ChannelRequest request) {
		return ChannelResponse.from(channelService.update(memberId, id, request.name(), request.accessPeriod()));
	}

}
