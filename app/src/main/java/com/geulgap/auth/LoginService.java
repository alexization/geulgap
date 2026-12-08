package com.geulgap.auth;

import java.time.Instant;
import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

import com.geulgap.member.MemberRepository;

@Service
class LoginService {

	private final MemberRepository members;

	private final PasswordEncoder passwordEncoder;

	private final AccessTokenIssuer accessTokenIssuer;

	LoginService(MemberRepository members, PasswordEncoder passwordEncoder, AccessTokenIssuer accessTokenIssuer) {
		this.members = members;
		this.passwordEncoder = passwordEncoder;
		this.accessTokenIssuer = accessTokenIssuer;
	}

	// 없는 이메일과 틀린 비밀번호는 같은 401이다. 로그인으로 가입 여부를 알아내지 못하게 한다.
	@Transactional(readOnly = true)
	String login(String email, String password) {
		return members.findByEmail(email.toLowerCase(Locale.ROOT))
			.filter((member) -> passwordEncoder.matches(password, member.getPasswordHash()))
			.map((member) -> accessTokenIssuer.issue(member.getId(), Instant.now()))
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.UNAUTHORIZED));
	}

}
