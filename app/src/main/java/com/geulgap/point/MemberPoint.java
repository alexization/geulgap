package com.geulgap.point;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
public class MemberPoint {

	@Id
	private Long memberId;

	private long balance;

	protected MemberPoint() {
	}

	public MemberPoint(Long memberId) {
		this.memberId = memberId;
	}

}
