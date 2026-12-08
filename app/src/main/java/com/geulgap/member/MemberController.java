package com.geulgap.member;

import java.nio.charset.StandardCharsets;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

import jakarta.validation.Valid;

@RestController
class MemberController {

	// BCrypt 인코더는 72바이트를 넘는 입력에 예외를 던진다.
	private static final int PASSWORD_MAX_BYTES = 72;

	private final MemberService memberService;

	MemberController(MemberService memberService) {
		this.memberService = memberService;
	}

	@PostMapping("/members")
	@ResponseStatus(HttpStatus.CREATED)
	MemberResponse signUp(@Valid @RequestBody SignUpRequest request) {
		if (request.password().getBytes(StandardCharsets.UTF_8).length > PASSWORD_MAX_BYTES) {
			throw new ErrorResponseException(HttpStatus.BAD_REQUEST);
		}
		try {
			return MemberResponse.from(memberService.signUp(request.email(), request.password(), request.nickname()));
		}
		// JPA는 유일 제약 위반을 DuplicateKeyException이 아닌 상위 타입으로 바꾼다. 입력 검증을 지난 가입에서 걸리는 제약은 이메일 유일뿐이다.
		catch (DataIntegrityViolationException ex) {
			throw new ErrorResponseException(HttpStatus.CONFLICT, ex);
		}
	}

	@GetMapping("/members/me")
	MemberResponse me(@CurrentMemberId Long memberId) {
		// 서명이 맞는 토큰의 회원이 없을 수 있다(DB를 비우고 같은 키를 쓸 때). 그 토큰은 쓸 수 없으니 401이다.
		return memberService.find(memberId)
			.map(MemberResponse::from)
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.UNAUTHORIZED));
	}

}
