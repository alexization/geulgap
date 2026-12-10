package com.geulgap.post;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface PostAccessRepository extends JpaRepository<PostAccess, Long> {

	boolean existsByReaderIdAndPostId(long readerId, long postId);

	Optional<PostAccess> findByReaderIdAndPostId(long readerId, long postId);

	// 보관함의 글 정보. 글과 판은 엔티티로 읽지 않는다(본문이 따라온다). 열람 권한은 기간 계산에 쓰려고 엔티티로 읽는다.
	// 보관함은 삭제된 글도 보여 주므로 deletedAt 조건이 없다. 가장 새 판은 소장본과 같은 기준(내용 번호가 가장 큰 판)이다.
	@Query("""
			select a, p.deletedAt, c.id, c.name, r.title
			from PostAccess a
			join Post p on p.id = a.postId
			join p.channel c
			join PostRevision r on r.postId = a.postId
			where a.readerId = :readerId and a.postId in :postIds
			  and r.revision = (select max(r2.revision) from PostRevision r2 where r2.postId = a.postId)""")
	List<LibraryRow> findForLibrary(long readerId, List<Long> postIds);

	record LibraryRow(PostAccess access, Instant postDeletedAt, Long channelId, String channelName, String title) {
	}

}
