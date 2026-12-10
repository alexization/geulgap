package com.geulgap.post;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import com.geulgap.channel.AccessPeriod;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
class PostAccess {

	// 기간 한정으로 산 독자가 글이 삭제된 뒤 소장본을 볼 수 있는 기간. 날짜나 시간대와 상관없이 336시간이다.
	private static final Duration LIMITED_PERIOD = Duration.ofDays(14);

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long readerId;

	private Long postId;

	// 산 판의 내용 번호. (postId, revision)이 판을 가리킨다.
	private long revision;

	// 구매 시점의 채널 열람 기간. 채널의 설정이 뒤에 바뀌어도 이 값은 그대로다.
	@Enumerated(EnumType.STRING)
	private AccessPeriod accessPeriod;

	protected PostAccess() {
	}

	PostAccess(Long readerId, Long postId, long revision, AccessPeriod accessPeriod) {
		this.readerId = readerId;
		this.postId = postId;
		this.revision = revision;
		this.accessPeriod = accessPeriod;
	}

	// 소장본을 볼 수 있는 기간이 끝나는 시각. 이 시각부터 못 본다. 410의 판단과 응답의 expiresAt이 이 값 하나를 쓴다.
	// 기간 한정으로 샀고 글이 삭제됐을 때만 있다. 글이 삭제되기 전에는 기간이 흐르지 않는다.
	Optional<Instant> expiresAt(Instant postDeletedAt) {
		if (accessPeriod != AccessPeriod.LIMITED || postDeletedAt == null) {
			return Optional.empty();
		}
		return Optional.of(postDeletedAt.plus(LIMITED_PERIOD));
	}

	Long getPostId() {
		return postId;
	}

	long getRevision() {
		return revision;
	}

	AccessPeriod getAccessPeriod() {
		return accessPeriod;
	}

}
