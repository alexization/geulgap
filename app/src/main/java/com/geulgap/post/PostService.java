package com.geulgap.post;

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

	PostService(PostRepository posts, ChannelRepository channels) {
		this.posts = posts;
		this.channels = channels;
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
		return new PostForPurchase(post.getPrice(), post.getChannel().getCreatorId());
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

	// 줄은 지우지 않는다. 삭제 시각은 뒤에 기간 한정 열람의 기준이 된다.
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
	private boolean canReadBody(Post post, Long memberId) {
		return post.getPrice() == 0 || post.getChannel().getCreatorId().equals(memberId);
	}

}
