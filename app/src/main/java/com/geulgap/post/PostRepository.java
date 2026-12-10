package com.geulgap.post;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface PostRepository extends JpaRepository<Post, Long> {

	// 삭제된 글은 없는 글로 다룬다. 글을 id로 찾을 때 findById 대신 이것을 쓴다.
	Optional<Post> findByIdAndDeletedAtIsNull(long id);

	// keyset 목록. 커서가 가리키는 글이 있는지는 보지 않는다. 채널을 fetch join으로 같이 읽어 글마다 채널 쿼리가 나가지 않는다.
	@Query("""
			select p from Post p join fetch p.channel
			where p.deletedAt is null and p.id < :cursor order by p.id desc""")
	List<Post> findPage(long cursor, Limit limit);

	@Query("""
			select p from Post p join fetch p.channel
			where p.channel.id = :channelId and p.deletedAt is null and p.id < :cursor order by p.id desc""")
	List<Post> findPageByChannel(long channelId, long cursor, Limit limit);

	// 글 엔티티로 읽지 않는다(본문이 따라온다). 통계는 삭제된 글의 제목도 보여 주므로 deletedAt 조건이 없다.
	@Query("select p.id, p.title from Post p where p.id in :ids")
	List<TitleRow> findTitles(List<Long> ids);

	record TitleRow(Long id, String title) {
	}

}
