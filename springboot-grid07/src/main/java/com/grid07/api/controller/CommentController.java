package com.grid07.api.controller;

import com.grid07.api.dto.CommentDto;
import com.grid07.api.service.CommentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/posts")
@RequiredArgsConstructor
public class CommentController {

    private final CommentService commentService;

    /**
     * POST /api/posts/{postId}/comments
     * Add a comment to a post.
     *
     * For BOT authors, the following Redis guardrails are enforced:
     *   • Horizontal Cap  – max 100 bot replies per post (429 if exceeded)
     *   • Vertical Cap    – max depth level 20 (429 if exceeded)
     *   • Cooldown Cap    – bot cannot interact with same human within 10 min (429 if exceeded)
     */
    @PostMapping("/{postId}/comments")
    public ResponseEntity<CommentDto.Response> addComment(
            @PathVariable Long postId,
            @Valid @RequestBody CommentDto.CreateRequest request) {
        CommentDto.Response response = commentService.addComment(postId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
