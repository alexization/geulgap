package com.geulgap.mock.behavior;

import org.springframework.stereotype.Component;

// 프로세스 전체가 같이 쓰는 지금 설정. 객체 하나를 통째로 갈아 끼워서 읽는 쪽이 반쯤 바뀐 설정을 보지 않는다.
@Component
public class CurrentBehavior {

	private volatile Behavior behavior = new Behavior(null, null);

	public Behavior get() {
		return behavior;
	}

	void replace(Behavior behavior) {
		this.behavior = behavior;
	}

}
