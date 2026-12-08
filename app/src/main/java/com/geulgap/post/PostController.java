package com.geulgap.post;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.geulgap.auth.CurrentMemberId;

import jakarta.validation.Valid;

@RestController
class PostController {

	private final PostService postService;

	PostController(PostService postService) {
		this.postService = postService;
	}

	@PostMapping("/posts")
	@ResponseStatus(HttpStatus.CREATED)
	PostResponse write(@CurrentMemberId Long memberId, @Valid @RequestBody PostRequest request) {
		return postService.write(memberId, request.title(), request.body(), request.price());
	}

	@GetMapping("/posts/{id}")
	PostResponse find(@CurrentMemberId Long memberId, @PathVariable long id) {
		return postService.find(memberId, id);
	}

	@PutMapping("/posts/{id}")
	PostResponse update(@CurrentMemberId Long memberId, @PathVariable long id,
			@Valid @RequestBody PostRequest request) {
		return postService.update(memberId, id, request.title(), request.body(), request.price());
	}

	@DeleteMapping("/posts/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@CurrentMemberId Long memberId, @PathVariable long id) {
		postService.delete(memberId, id);
	}

}
