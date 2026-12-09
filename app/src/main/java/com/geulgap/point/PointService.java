package com.geulgap.point;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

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
	// 바꾼 뒤 잔액이 0보다 작아지면 409이고 잔액도 포인트 내역도 바꾸지 않는다. 잔액은 0보다 작아지지 않는다는 규칙이 여기 한 곳에서 지켜진다.
	@Transactional
	public void change(long memberId, PointHistoryType type, long amount, long sourceId) {
		MemberPoint memberPoint = memberPoints.findForUpdate(memberId).orElseThrow();
		if (memberPoint.getBalance() + amount < 0) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		memberPoint.change(amount);
		pointHistories.save(new PointHistory(memberId, type, amount, memberPoint.getBalance(), sourceId));
	}

	// 포인트 줄은 가입 때 생기므로 항상 있다.
	@Transactional(readOnly = true)
	long balance(long memberId) {
		return memberPoints.findById(memberId).orElseThrow().getBalance();
	}

	// 커서가 없는 첫 페이지는 커서가 가장 큰 수인 것으로 다뤄, 커서가 있을 때와 같은 쿼리를 쓴다.
	@Transactional(readOnly = true)
	PointHistoryListResponse histories(long memberId, Long cursor) {
		return PointHistoryListResponse.of(pointHistories.findByMemberIdAndIdLessThanOrderByIdDesc(
				memberId, cursor == null ? Long.MAX_VALUE : cursor, PointHistoryListResponse.QUERY_LIMIT));
	}

}
