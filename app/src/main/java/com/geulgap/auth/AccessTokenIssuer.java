package com.geulgap.auth;

import java.time.Duration;
import java.time.Instant;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

@Component
public class AccessTokenIssuer {

	private static final Duration LIFETIME = Duration.ofHours(24);

	private final JwtEncoder jwtEncoder;

	AccessTokenIssuer(JwtEncoder jwtEncoder) {
		this.jwtEncoder = jwtEncoder;
	}

	// 발급 시각을 받는 것은 테스트가 과거 시각으로 만료된 토큰을 만들 수 있게 하려는 것이다.
	public String issue(long memberId, Instant issuedAt) {
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.subject(String.valueOf(memberId))
			.issuedAt(issuedAt)
			.expiresAt(issuedAt.plus(LIFETIME))
			.build();
		return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();
	}

}
