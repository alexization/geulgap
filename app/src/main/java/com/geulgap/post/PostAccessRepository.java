package com.geulgap.post;

import org.springframework.data.jpa.repository.JpaRepository;

interface PostAccessRepository extends JpaRepository<PostAccess, Long> {

	boolean existsByReaderIdAndPostId(long readerId, long postId);

}
