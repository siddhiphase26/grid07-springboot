package com.grid07.api.dto;

import com.grid07.api.entity.Post;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

public class CommentDto {

    @Data
    public static class CreateRequest {
        @NotNull
        private Long authorId;

        @NotNull
        private Post.AuthorType authorType;

        @NotBlank
        private String content;

        /**
         * Depth level of this comment in the thread.
         * Must be >= 1. Top-level comment = 1.
         */
        @NotNull
        @Min(1)
        private Integer depthLevel;

        /**
         * Required only when authorType = BOT.
         * The human user ID whose post is being replied to (for cooldown checks).
         */
        private Long targetUserId;
    }

    @Data
    public static class Response {
        private Long id;
        private Long postId;
        private Long authorId;
        private Post.AuthorType authorType;
        private String content;
        private int depthLevel;
        private String createdAt;
    }
}
