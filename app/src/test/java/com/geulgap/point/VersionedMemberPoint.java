package com.geulgap.point;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

// 동시 구매 실험의 낙관적 락 전용이다. MemberPoint와 같은 member_point 줄을 버전 칸까지 읽는다. 버전 칸은 테스트의 DB에만 있다(R__experiment_member_point_version.sql).
@Entity
@Table(name = "member_point")
class VersionedMemberPoint {

	@Id
	private Long memberId;

	private long balance;

	@Version
	private long version;

	protected VersionedMemberPoint() {
	}

	long getBalance() {
		return balance;
	}

	void change(long amount) {
		this.balance += amount;
	}

}
