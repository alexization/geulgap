package com.geulgap;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	MySQLContainer mysqlContainer() {
		return new MySQLContainer(DockerImageName.parse("mysql:8.4"));
	}

	// 구매가 발송을 부르므로 구매하는 모든 테스트에 필요하다.
	// 테스트 클래스마다 두면 컨텍스트가 클래스마다 갈라져 컨텍스트와 MySQL 컨테이너가 그만큼 더 뜬다.
	@Bean(destroyMethod = "close")
	FakeSender fakeSender() {
		return new FakeSender();
	}

	@Bean
	DynamicPropertyRegistrar senderBaseUrl(FakeSender fakeSender) {
		return registry -> registry.add("geulgap.sender.base-url", fakeSender::baseUrl);
	}

}
