package com.geulgap;

import java.time.Clock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class GeulgapApplication {

	public static void main(String[] args) {
		SpringApplication.run(GeulgapApplication.class, args);
	}

	// 소장본의 열람 기간이 지났는지 판단할 때 지금 시각을 여기서 받는다. 테스트가 이 빈을 바꿔 끼운다.
	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}
