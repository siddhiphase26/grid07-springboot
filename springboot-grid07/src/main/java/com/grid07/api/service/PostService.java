package com.grid07.api.service;

import com.grid07.api.dto.PostDto;
import com.grid07.api.entity.Post;
import com.grid07.api.entity.PostLike;
import com.grid07.api.repository.PostLikeRepository;
import com.grid07.api.repository.PostRepository;
import com.grid07.api.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PostService {

    private final PostRepository postRepository;
    private final PostLikeRepository postLikeRepository;
    private final UserRepository userRepository;
    private final RedisGuardrailService redisGuardrailService;

    @Transactional
    public PostDto.Response createPost(PostDto.CreateRequest request) {
        Post post = Post.builder()
                .authorId(request.getAuthorId())
                .authorType(request.getAuthorType())
                .content(request.getContent())
                .build();

        Post saved = postRepository.save(post);
        log.info("Post created: id={} by {}:{}", saved.getId(), saved.getAuthorType(), saved.getAuthorId());
        return toResponse(saved);
    }

    @Transactional
    public PostDto.Response likePost(Long postId, Long userId) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new IllegalArgumentException("Post not found: " + postId));

        // Verify the user exists
        userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        // Idempotency: ignore duplicate likes
        if (postLikeRepository.existsByPostIdAndUserId(postId, userId)) {
            log.info("User {} already liked post {}", userId, postId);
            PostDto.Response response = toResponse(post);
            response.setViralityScore(redisGuardrailService.getViralityScore(postId));
            return response;
        }

        // Persist the like
        postLikeRepository.save(PostLike.builder()
                .postId(postId)
                .userId(userId)
                .build());

        // Update virality score: +20 for human like
        Long score = redisGuardrailService.addHumanLikeScore(postId);
        log.info("Post {} liked by user {}. Virality score: {}", postId, userId, score);

        PostDto.Response response = toResponse(post);
        response.setViralityScore(score);
        return response;
    }

    public PostDto.Response getPost(Long postId) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new IllegalArgumentException("Post not found: " + postId));
        PostDto.Response response = toResponse(post);
        response.setViralityScore(redisGuardrailService.getViralityScore(postId));
        return response;
    }

    private PostDto.Response toResponse(Post post) {
        PostDto.Response response = new PostDto.Response();
        response.setId(post.getId());
        response.setAuthorId(post.getAuthorId());
        response.setAuthorType(post.getAuthorType());
        response.setContent(post.getContent());
        response.setCreatedAt(post.getCreatedAt() != null ? post.getCreatedAt().toString() : null);
        response.setViralityScore(redisGuardrailService.getViralityScore(post.getId()));
        return response;
    }
}
