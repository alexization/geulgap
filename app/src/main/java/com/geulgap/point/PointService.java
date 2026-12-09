package com.geulgap.point;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PointService {

	private final MemberPointRepository memberPoints;

	private final PointHistoryRepository pointHistories;

	PointService(MemberPointRepository memberPoints, PointHistoryRepository pointHistories) {
		this.memberPoints = memberPoints;
		this.pointHistories = pointHistories;
	}

	// 잔액을 바꾸는 유일한 길이다. 잔액 변경과 포인트 내역 한 줄이 한 트랜잭션에 묶여서 "잔액 = 포인트 내역의 합"이 지켜진다.
	// 부른 쪽의 트랜잭션에 합류한다. 포인트 줄을 잠그므로, 다른 줄도 잠그는 쪽은 그 줄을 먼저 잠근다(충전 줄 → 포인트 줄).
	@Transactional
	public void change(long memberId, PointHistoryType type, long amount, long sourceId) {
		MemberPoint memberPoint = memberPoints.findForUpdate(memberId).orElseThrow();
		memberPoint.change(amount);
		pointHistories.save(new PointHistory(memberId, type, amount, memberPoint.getBalance(), sourceId));
	}

}
