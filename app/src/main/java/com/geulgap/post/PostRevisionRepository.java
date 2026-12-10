package com.geulgap.post;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface PostRevisionRepository extends JpaRepository<PostRevision, PostRevision.Key> {

	boolean existsByPostIdAndRevision(long postId, long revision);

	// save로 넣지 않는다. 다른 구매가 같은 판을 먼저 넣었어도 예외가 나지 않아 구매의 트랜잭션이 깨지지 않는다.
	// 판이 이미 있으면 on duplicate key update가 아무 값도 바꾸지 않는다.
	@Modifying
	@Query(value = """
			insert into post_revision (post_id, revision, title, body) values (:postId, :revision, :title, :body)
			on duplicate key update post_id = post_id""", nativeQuery = true)
	void insertIfAbsent(long postId, long revision, String title, String body);

	// 가장 새 판은 저장 순서가 아니라 내용 번호로 정한다.
	PostRevision findFirstByPostIdOrderByRevisionDesc(long postId);

}
