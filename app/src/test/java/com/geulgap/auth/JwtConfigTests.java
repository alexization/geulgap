package com.geulgap.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.oauth2.jwt.JwtEncoder;

class JwtConfigTests {

	// app처럼 풀리지 않는 ${...}를 기동 실패로 다루게 한다.
	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
		.withUserConfiguration(JwtConfig.class);

	@Test
	@DisplayName("JWT_SECRET이 없으면 뜨지 않는다")
	void failsWithoutSecret() {
		runner.run((context) -> assertThat(context).hasFailed()
			.getFailure()
			.rootCause()
			.hasMessageContaining("JWT_SECRET"));
	}

	@Test
	@DisplayName("JWT_SECRET이 32바이트보다 짧으면 뜨지 않는다")
	void failsWithShortSecret() {
		runner.withPropertyValues("JWT_SECRET=" + "a".repeat(31))
			.run((context) -> assertThat(context).hasFailed()
				.getFailure()
				.rootCause()
				.hasMessageContaining("32바이트"));
	}

	@Test
	@DisplayName("JWT_SECRET이 32바이트면 뜬다")
	void startsWith32ByteSecret() {
		runner.withPropertyValues("JWT_SECRET=" + "a".repeat(32))
			.run((context) -> assertThat(context).hasSingleBean(JwtEncoder.class));
	}

}
