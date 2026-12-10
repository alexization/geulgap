package com.geulgap.purchase;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

import com.geulgap.notification.NotificationService;
import com.geulgap.point.MemberPointRepository;
import com.geulgap.point.PointHistoryType;
import com.geulgap.point.PointService;
import com.geulgap.post.PostForLibrary;
import com.geulgap.post.PostForPurchase;
import com.geulgap.post.PostService;
import com.geulgap.stats.SalesStatService;

@Service
class PurchaseService {

	private final PurchaseRepository purchases;

	private final MemberPointRepository memberPoints;

	private final PostService postService;

	private final PointService pointService;

	private final NotificationService notificationService;

	private final SalesStatService salesStatService;

	PurchaseService(PurchaseRepository purchases, MemberPointRepository memberPoints, PostService postService,
			PointService pointService, NotificationService notificationService, SalesStatService salesStatService) {
		this.purchases = purchases;
		this.memberPoints = memberPoints;
		this.postService = postService;
		this.pointService = pointService;
		this.notificationService = notificationService;
		this.salesStatService = salesStatService;
	}

	// 이미 구매한 글이면 그 구매를 돌려주고 포인트를 빼지 않는다.
	// 글 정보 읽기, 구매 저장, 잔액 차감, 열람 권한 부여, 판매 알림 저장과 발송, 판매 통계 갱신이 한 트랜잭션이다. 잔액이 모자라면 구매 줄도 같이 되돌려진다.
	@Transactional
	Purchase purchase(long readerId, long postId) {
		// 트랜잭션의 첫 문장이어야 한다. 락보다 먼저 일반 조회를 하면 그 시점의 데이터를 트랜잭션이 끝날 때까지 본다.
		// 같은 독자의 구매는 여기서 차례로 줄을 서고, 앞 구매가 커밋한 뒤의 데이터를 보고 시작한다. 읽은 값은 쓰지 않는다.
		memberPoints.findForUpdate(readerId);
		// 글 조회보다 먼저 본다. 구매한 글이 그사이 삭제되거나 무료로 바뀌어도 다시 온 요청은 첫 결과를 받는다.
		Optional<Purchase> purchased = purchases.findByReaderIdAndPostId(readerId, postId);
		if (purchased.isPresent()) {
			return purchased.get();
		}
		PostForPurchase post = postService.findForPurchase(postId);
		// 자기 글을 먼저 본다. 자기 무료 글은 403이다.
		if (post.creatorId() == readerId) {
			throw new ErrorResponseException(HttpStatus.FORBIDDEN);
		}
		if (post.price() == 0) {
			throw new ErrorResponseException(HttpStatus.CONFLICT);
		}
		Purchase purchase = purchases.save(new Purchase(readerId, postId, post.price(), post.creatorId()));
		pointService.change(readerId, PointHistoryType.PURCHASE, -post.price(), purchase.getId());
		postService.grantAccess(readerId, postId);
		// 일부러 구매의 트랜잭션 안에서, 포인트 줄을 잠근 채로 발송을 부른다. 발송이 걸리는 만큼 구매가 느려지고, 발송이 실패하면 구매가 되돌아간다.
		// 통계를 발송 뒤에 둔다. 앞에 두면 창작자 통계 줄을 잠근 채 발송을 기다려, 그 창작자의 글을 사는 다른 독자가 전부 기다린다.
		notificationService.notifySale(post.creatorId(), purchase.getId(), post.title(), post.price());
		salesStatService.record(postId, post.creatorId(), post.price());
		return purchase;
	}

	// 커서가 없는 첫 페이지는 커서가 가장 큰 수인 것으로 다뤄, 커서가 있을 때와 같은 쿼리를 쓴다.
	@Transactional(readOnly = true)
	LibraryResponse library(long readerId, Long cursor) {
		List<Purchase> rows = purchases.findByReaderIdAndIdLessThanOrderByIdDesc(
				readerId, cursor == null ? Long.MAX_VALUE : cursor, LibraryResponse.QUERY_LIMIT);
		List<Purchase> page = LibraryResponse.page(rows);
		// 구매가 없으면 글 정보를 묻지 않는다. 구매한 글마다 열람 권한과 판이 있어 글 id마다 정확히 하나가 온다.
		Map<Long, PostForLibrary> posts = page.isEmpty() ? Map.of()
				: postService.findForLibrary(readerId, page.stream().map(Purchase::getPostId).toList()).stream()
					.collect(Collectors.toMap(PostForLibrary::postId, Function.identity()));
		return LibraryResponse.of(rows, posts);
	}

}
