package com.geulgap.post;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

interface PostRepository extends JpaRepository<Post, Long> {

	// 삭제된 글은 없는 글로 다룬다. 글을 id로 찾을 때 findById 대신 이것을 쓴다.
	Optional<Post> findByIdAndDeletedAtIsNull(long id);

	// keyset 목록. 커서가 가리키는 글이 있는지는 보지 않는다. 채널은 지연 로딩인 채로 둔다.
	List<Post> findByDeletedAtIsNullAndIdLessThanOrderByIdDesc(long cursor, Limit limit);

	List<Post> findByChannelIdAndDeletedAtIsNullAndIdLessThanOrderByIdDesc(long channelId, long cursor, Limit limit);

}
