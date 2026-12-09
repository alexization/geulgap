package com.geulgap.mock.behavior;

// PUT /behavior의 본문이자 응답이다. 빠진 칸은 0이다.
// Jackson 3.1은 primitive 칸이 빠지면 역직렬화를 실패시켜서 Long, Double로 받고 null을 0으로 바꾼다.
public record Behavior(Pg pg, Sender sender) {

	public Behavior {
		pg = pg == null ? new Pg(null, null, null) : pg;
		sender = sender == null ? new Sender(null, null) : sender;
	}

	public record Pg(Long delayMs, Double errorRate, Double declineRate) {

		public Pg {
			delayMs = delayMs == null ? 0 : delayMs;
			errorRate = errorRate == null ? 0 : errorRate;
			declineRate = declineRate == null ? 0 : declineRate;
		}

	}

	public record Sender(Long delayMs, Double errorRate) {

		public Sender {
			delayMs = delayMs == null ? 0 : delayMs;
			errorRate = errorRate == null ? 0 : errorRate;
		}

	}

}
