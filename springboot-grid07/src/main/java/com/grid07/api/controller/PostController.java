package com.grid07.api.controller;

import com.grid07.api.dto.LikeDto;
import com.grid07.api.dto.PostDto;
import com.grid07.api.service.PostService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/posts")
@RequiredArgsConstructor
public class PostController {

    private final PostService postService;

    /**
     * POST /api/posts
     * Create a new post authored by a User or a Bot.
     */
    @PostMapping
    public ResponseEntity<PostDto.Response> createPost(@Valid @RequestBody PostDto.CreateRequest request) {
        PostDto.Response response = postService.createPost(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * GET /api/posts/{postId}
     * Fetch a single post with its current virality score.
     */
    @GetMapping("/{postId}")
    public ResponseEntity<PostDto.Response> getPost(@PathVariable Long postId) {
        return ResponseEntity.ok(postService.getPost(postId));
    }

    /**
     * POST /api/posts/{postId}/like
     * Like a post as a human user. Grants +20 virality points.
     */
    @PostMapping("/{postId}/like")
    public ResponseEntity<PostDto.Response> likePost(
            @PathVariable Long postId,
            @Valid @RequestBody LikeDto.Request request) {
        PostDto.Response response = postService.likePost(postId, request.getUserId());
        return ResponseEntity.ok(response);
    }
}
