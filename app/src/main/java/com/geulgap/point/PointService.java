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
	@Transactional
	public void change(long memberId, PointHistoryType type, long amount, long sourceId) {
		MemberPoint memberPoint = memberPoints.findForUpdate(memberId).orElseThrow();
		memberPoint.change(amount);
		pointHistories.save(new PointHistory(memberId, type, amount, memberPoint.getBalance(), sourceId));
	}

	// 동시 구매에서 잔액이 틀어지는 것을 재현하려고 일부러 락을 뺐다. 잔액을 change로만 바꾼다는 규칙의 임시 예외다. 포인트 줄을 findById로 읽어서, 같은 독자의 구매 둘이 같은 잔액을 읽고 각자 뺀 값을 저장하면 한쪽의 차감이 사라진다.
	@Transactional
	public void spendWithoutLock(long memberId, long price, long purchaseId) {
		MemberPoint memberPoint = memberPoints.findById(memberId).orElseThrow();
		if (memberPoint.getBalance() < price) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		memberPoint.change(-price);
		pointHistories.save(new PointHistory(memberId, PointHistoryType.PURCHASE, -price, memberPoint.getBalance(), purchaseId));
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
