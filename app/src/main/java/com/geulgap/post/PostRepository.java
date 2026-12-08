package com.geulgap.post;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

interface PostRepository extends JpaRepository<Post, Long> {

	// 삭제된 글은 없는 글로 다룬다. 글을 id로 찾을 때 findById 대신 이것을 쓴다.
	Optional<Post> findByIdAndDeletedAtIsNull(long id);

}
