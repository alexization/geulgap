package com.geulgap.post;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

interface PostAccessRepository extends JpaRepository<PostAccess, Long> {

	boolean existsByReaderIdAndPostId(long readerId, long postId);

	Optional<PostAccess> findByReaderIdAndPostId(long readerId, long postId);

}
