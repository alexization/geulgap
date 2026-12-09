package com.geulgap.point;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class MemberPoint {

	// 보유 한도. 충전하면 잔액이 이 값을 넘게 되는 요청은 거절된다.
	public static final long BALANCE_LIMIT = 500_000;

	@Id
	private Long memberId;

	private long balance;

	protected MemberPoint() {
	}

	public MemberPoint(Long memberId) {
		this.memberId = memberId;
	}

	public long getBalance() {
		return balance;
	}

	void change(long amount) {
		this.balance += amount;
	}

}
