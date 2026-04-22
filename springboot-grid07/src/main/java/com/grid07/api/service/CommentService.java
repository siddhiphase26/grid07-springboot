package com.grid07.api.service;

import com.grid07.api.dto.CommentDto;
import com.grid07.api.entity.Comment;
import com.grid07.api.entity.Post;
import com.grid07.api.repository.BotRepository;
import com.grid07.api.repository.CommentRepository;
import com.grid07.api.repository.PostRepository;
import com.grid07.api.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@RequiredArgsConstructor
public class CommentService {

    private final CommentRepository commentRepository;
    private final PostRepository postRepository;
    private final UserRepository userRepository;
    private final BotRepository botRepository;
    private final RedisGuardrailService redisGuardrailService;

    /**
     * Add a comment to a post, enforcing all Redis guardrails for bot authors.
     *
     * Guardrail enforcement order (fail-fast):
     *  1. Vertical Cap   – depthLevel must not exceed 20
     *  2. Cooldown Cap   – bot must not have interacted with this human in last 10 min
     *  3. Horizontal Cap – post must not already have 100 bot replies
     *
     * Only after ALL guardrails pass do we write to PostgreSQL.
     * If any Redis check fails, the DB transaction never starts, ensuring
     * data integrity: Redis is the gatekeeper, Postgres is the source of truth.
     */
    @Transactional
    public CommentDto.Response addComment(Long postId, CommentDto.CreateRequest request) {
        // 1. Validate the post exists
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Post not found: " + postId));

        boolean isBot = request.getAuthorType() == Post.AuthorType.BOT;

        if (isBot) {
            // Validate bot exists
            botRepository.findById(request.getAuthorId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Bot not found: " + request.getAuthorId()));

            // ── Guardrail 1: Vertical Cap ─────────────────────────────────
            if (!redisGuardrailService.isDepthAllowed(request.getDepthLevel())) {
                log.warn("Vertical cap exceeded. depthLevel={} for post {}", request.getDepthLevel(), postId);
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Vertical cap exceeded: comment thread cannot exceed 20 levels deep.");
            }

            // ── Guardrail 2: Cooldown Cap ─────────────────────────────────
            if (request.getTargetUserId() != null) {
                boolean cooldownOk = redisGuardrailService
                        .checkAndSetCooldown(request.getAuthorId(), request.getTargetUserId());
                if (!cooldownOk) {
                    throw new ResponseStatusException(
                            HttpStatus.TOO_MANY_REQUESTS,
                            "Cooldown active: bot " + request.getAuthorId()
                                    + " cannot interact with user " + request.getTargetUserId()
                                    + " more than once per 10 minutes.");
                }
            }

            // ── Guardrail 3: Horizontal Cap ───────────────────────────────
            // This uses an atomic Lua script — safe under 200 concurrent requests.
            boolean horizontalOk = redisGuardrailService.checkAndIncrementBotCount(postId);
            if (!horizontalOk) {
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Horizontal cap exceeded: post " + postId
                                + " cannot have more than 100 bot replies.");
            }

            // All guardrails passed → persist to DB
            Comment comment = persistComment(postId, request);

            // Update virality score: +1 for bot reply
            Long score = redisGuardrailService.addBotReplyScore(postId);
            log.info("Bot {} commented on post {}. Virality score: {}", request.getAuthorId(), postId, score);

            // Phase 3 – Notification throttling
            if (request.getTargetUserId() != null) {
                String botName = botRepository.findById(request.getAuthorId())
                        .map(b -> b.getName())
                        .orElse("Bot " + request.getAuthorId());
                String notifMessage = botName + " replied to your post";
                redisGuardrailService.handleBotNotification(request.getTargetUserId(), notifMessage);
            }

            return toResponse(comment);

        } else {
            // Human comment — no guardrails, just persist
            userRepository.findById(request.getAuthorId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "User not found: " + request.getAuthorId()));

            Comment comment = persistComment(postId, request);

            // Update virality score: +50 for human comment
            Long score = redisGuardrailService.addHumanCommentScore(postId);
            log.info("User {} commented on post {}. Virality score: {}", request.getAuthorId(), postId, score);

            return toResponse(comment);
        }
    }

    private Comment persistComment(Long postId, CommentDto.CreateRequest request) {
        Comment comment = Comment.builder()
                .postId(postId)
                .authorId(request.getAuthorId())
                .authorType(request.getAuthorType())
                .content(request.getContent())
                .depthLevel(request.getDepthLevel())
                .build();
        return commentRepository.save(comment);
    }

    private CommentDto.Response toResponse(Comment comment) {
        CommentDto.Response response = new CommentDto.Response();
        response.setId(comment.getId());
        response.setPostId(comment.getPostId());
        response.setAuthorId(comment.getAuthorId());
        response.setAuthorType(comment.getAuthorType());
        response.setContent(comment.getContent());
        response.setDepthLevel(comment.getDepthLevel());
        response.setCreatedAt(comment.getCreatedAt() != null ? comment.getCreatedAt().toString() : null);
        return response;
    }
}
