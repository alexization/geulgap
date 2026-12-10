package com.geulgap.post;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

import com.geulgap.channel.Channel;
import com.geulgap.channel.ChannelRepository;

@Service
public class PostService {

	private final PostRepository posts;

	private final ChannelRepository channels;

	private final PostAccessRepository postAccesses;

	private final PostRevisionRepository postRevisions;

	private final Clock clock;

	PostService(PostRepository posts, ChannelRepository channels, PostAccessRepository postAccesses,
			PostRevisionRepository postRevisions, Clock clock) {
		this.posts = posts;
		this.channels = channels;
		this.postAccesses = postAccesses;
		this.postRevisions = postRevisions;
		this.clock = clock;
	}

	@Transactional
	PostResponse write(long memberId, String title, String body, long price) {
		Channel channel = channels.findByCreatorId(memberId)
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.FORBIDDEN));
		return PostResponse.of(posts.save(new Post(channel, title, body, price)), true);
	}

	// open-in-view가 꺼져 있어 글의 채널은 이 트랜잭션 안에서만 읽힌다. 본문을 가릴지 여기서 정해 돌려준다.
	@Transactional(readOnly = true)
	PostResponse find(Long memberId, long id) {
		Post post = posts.findByIdAndDeletedAtIsNull(id)
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
		return PostResponse.of(post, canReadBody(post, memberId));
	}

	// 구매가 글을 읽는 유일한 길이다. 구매의 트랜잭션 안에서 불리면 그 트랜잭션에 합류한다.
	@Transactional(readOnly = true)
	public PostForPurchase findForPurchase(long id) {
		Post post = posts.findByIdAndDeletedAtIsNull(id)
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
		return new PostForPurchase(post.getPrice(), post.getChannel().getCreatorId(), post.getTitle());
	}

	// 구매만 부른다. 구매의 트랜잭션에 합류해서, 구매가 되돌려지면 열람 권한도 같이 되돌려진다.
	// 판을 열람 권한보다 먼저 저장한다. 열람 권한이 판을 외래 키로 가리킨다.
	@Transactional
	public void grantAccess(long readerId, long postId) {
		// 구매가 같은 트랜잭션에서 방금 읽은 글이라 영속성 컨텍스트에 있다.
		Post post = posts.findById(postId).orElseThrow();
		// 판을 넣는 insert 문은 판이 이미 있으면 그 줄을 트랜잭션이 끝날 때까지 잠근다.
		// 있는지 먼저 보지 않으면 같은 글을 사는 구매가 전부 그 줄의 락을 기다린다.
		if (!postRevisions.existsByPostIdAndRevision(postId, post.getRevision())) {
			postRevisions.insertIfAbsent(postId, post.getRevision(), post.getTitle(), post.getBody());
		}
		postAccesses.save(new PostAccess(readerId, postId, post.getRevision(), post.getChannel().getAccessPeriod()));
	}

	@Transactional(readOnly = true)
	OwnedCopyResponse findOwnedCopy(long memberId, long postId) {
		PostAccess access = findAccess(memberId, postId); // 열람 권한이 없으면 여기서 404다.
		Instant expiresAt = expiresAtUnlessExpired(access, postId);
		return OwnedCopyResponse.of(postRevisions.findFirstByPostIdOrderByRevisionDesc(postId),
				access.getAccessPeriod(), expiresAt);
	}

	// 보관함만 부른다. 보관함의 트랜잭션에 합류한다. 글 id마다 하나씩 돌려준다(순서는 정하지 않는다).
	@Transactional(readOnly = true)
	public List<PostForLibrary> findForLibrary(long readerId, List<Long> postIds) {
		return postAccesses.findForLibrary(readerId, postIds).stream()
			.map(row -> new PostForLibrary(row.access().getPostId(), row.title(), row.channelId(), row.channelName(),
					row.access().getAccessPeriod(), row.access().expiresAt(row.postDeletedAt()).orElse(null)))
			.toList();
	}

	// 판매 통계만 부른다. 글 id에서 제목으로 가는 Map이다. 삭제된 글의 제목도 준다.
	@Transactional(readOnly = true)
	public Map<Long, String> findTitles(List<Long> postIds) {
		return posts.findTitles(postIds).stream()
			.collect(Collectors.toMap(PostRepository.TitleRow::id, PostRepository.TitleRow::title));
	}

	// 소장본과 순서가 같고 읽는 판만 다르다. 열람 권한 줄에 적힌 번호의 판이다.
	@Transactional(readOnly = true)
	OwnedCopyResponse findPurchasedCopy(long memberId, long postId) {
		PostAccess access = findAccess(memberId, postId);
		Instant expiresAt = expiresAtUnlessExpired(access, postId);
		// 열람 권한이 판을 외래 키로 가리켜서 판은 반드시 있다.
		return OwnedCopyResponse.of(
				postRevisions.findById(new PostRevision.Key(postId, access.getRevision())).orElseThrow(),
				access.getAccessPeriod(), expiresAt);
	}

	// 기간이 끝나는 시각이 지났으면 410이다. 그 시각부터 못 본다. 지나지 않았으면 그 시각을 준다(없으면 null).
	private Instant expiresAtUnlessExpired(PostAccess access, long postId) {
		// 소장본은 삭제된 글도 보여 준다. 삭제 시각이 기간의 기준이라 findByIdAndDeletedAtIsNull이 아니라 findById로 읽는다.
		Post post = posts.findById(postId).orElseThrow();
		Instant expiresAt = access.expiresAt(post.getDeletedAt()).orElse(null);
		if (expiresAt != null && !clock.instant().isBefore(expiresAt)) {
			throw new ErrorResponseException(HttpStatus.GONE);
		}
		return expiresAt;
	}

	// 열람 권한 줄이 없으면 404다. 없는 글, 구매하지 않은 회원, 그 글의 창작자가 모두 여기서 걸린다.
	private PostAccess findAccess(long memberId, long postId) {
		return postAccesses.findByReaderIdAndPostId(memberId, postId)
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

	@Transactional(readOnly = true)
	PostListResponse list(Long cursor) {
		return PostListResponse.of(posts.findPage(
				cursorOrMax(cursor), PostListResponse.QUERY_LIMIT));
	}

	// 글이 없는 채널(빈 목록)과 없는 채널(404)을 가르려고 채널이 있는지 먼저 본다.
	@Transactional(readOnly = true)
	PostListResponse listByChannel(long channelId, Long cursor) {
		if (!channels.existsById(channelId)) {
			throw new ErrorResponseException(HttpStatus.NOT_FOUND);
		}
		return PostListResponse.of(posts.findPageByChannel(
				channelId, cursorOrMax(cursor), PostListResponse.QUERY_LIMIT));
	}

	@Transactional
	PostResponse update(long memberId, long id, String title, String body, long price) {
		Post post = findOwn(memberId, id);
		post.update(title, body, price);
		return PostResponse.of(post, true);
	}

	// 줄은 지우지 않는다. 삭제 시각은 기간 한정 열람의 기준이 된다.
	@Transactional
	void delete(long memberId, long id) {
		findOwn(memberId, id).delete();
	}

	// 판단 순서는 있는가(404) → 내 글인가(403)다. 남의 글이 있다는 것은 상세로 누구에게나 보이므로 404로 숨기지 않는다.
	private Post findOwn(long memberId, long id) {
		Post post = posts.findByIdAndDeletedAtIsNull(id)
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
		if (!post.getChannel().getCreatorId().equals(memberId)) {
			throw new ErrorResponseException(HttpStatus.FORBIDDEN);
		}
		return post;
	}

	// 커서가 없는 첫 페이지는 커서가 가장 큰 수인 것으로 다뤄, 커서가 있을 때와 같은 쿼리를 쓴다.
	private static long cursorOrMax(Long cursor) {
		return cursor == null ? Long.MAX_VALUE : cursor;
	}

	// 이 요청이 본문을 볼 수 있는가를 정하는 유일한 곳. memberId는 토큰 없는 요청이면 null이다.
	// 무료 글과 창작자를 먼저 봐서, 열람 권한 쿼리는 로그인한 회원이 남의 유료 글을 볼 때만 나간다.
	private boolean canReadBody(Post post, Long memberId) {
		return post.getPrice() == 0 || post.getChannel().getCreatorId().equals(memberId)
				|| (memberId != null && postAccesses.existsByReaderIdAndPostId(memberId, post.getId()));
	}

}
