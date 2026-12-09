package com.geulgap.charge;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// 테스트는 이것을 꺼서 복구 작업이 다른 테스트의 대기 충전을 건드리지 않게 하고, recover()를 직접 부른다.
// 스케줄 작업이 복구 작업 하나라 charge 패키지에 둔다.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "geulgap.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {

}
