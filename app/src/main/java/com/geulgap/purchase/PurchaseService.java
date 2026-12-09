package com.geulgap.purchase;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geulgap.point.PointService;
import com.geulgap.post.PostForPurchase;
import com.geulgap.post.PostService;

@Service
class PurchaseService {

	private final PurchaseRepository purchases;

	private final PostService postService;

	private final PointService pointService;

	PurchaseService(PurchaseRepository purchases, PostService postService, PointService pointService) {
		this.purchases = purchases;
		this.postService = postService;
		this.pointService = pointService;
	}

	// 글 정보 읽기, 구매 저장, 잔액 차감이 한 트랜잭션이다. 잔액이 모자라면 구매 줄도 같이 되돌려진다.
	@Transactional
	Purchase purchase(long readerId, long postId) {
		PostForPurchase post = postService.findForPurchase(postId);
		Purchase purchase = purchases.save(new Purchase(readerId, postId, post.price(), post.creatorId()));
		pointService.spendWithoutLock(readerId, post.price(), purchase.getId());
		return purchase;
	}

}
