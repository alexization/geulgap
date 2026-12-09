package com.geulgap.purchase;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geulgap.point.MemberPointRepository;
import com.geulgap.point.PointHistoryType;
import com.geulgap.point.PointService;
import com.geulgap.post.PostForPurchase;
import com.geulgap.post.PostService;

@Service
class PurchaseService {

	private final PurchaseRepository purchases;

	private final MemberPointRepository memberPoints;

	private final PostService postService;

	private final PointService pointService;

	PurchaseService(PurchaseRepository purchases, MemberPointRepository memberPoints, PostService postService,
			PointService pointService) {
		this.purchases = purchases;
		this.memberPoints = memberPoints;
		this.postService = postService;
		this.pointService = pointService;
	}

	// 글 정보 읽기, 구매 저장, 잔액 차감이 한 트랜잭션이다. 잔액이 모자라면 구매 줄도 같이 되돌려진다.
	@Transactional
	Purchase purchase(long readerId, long postId) {
		// 트랜잭션의 첫 문장이어야 한다. 락보다 먼저 일반 조회를 하면 그 시점의 데이터를 트랜잭션이 끝날 때까지 본다.
		// 같은 독자의 구매는 여기서 차례로 줄을 서고, 앞 구매가 커밋한 뒤의 데이터를 보고 시작한다. 읽은 값은 쓰지 않는다.
		memberPoints.findForUpdate(readerId);
		PostForPurchase post = postService.findForPurchase(postId);
		Purchase purchase = purchases.save(new Purchase(readerId, postId, post.price(), post.creatorId()));
		pointService.change(readerId, PointHistoryType.PURCHASE, -post.price(), purchase.getId());
		return purchase;
	}

}
