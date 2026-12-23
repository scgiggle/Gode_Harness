package com.gode.domain.learning.mistake.model;

/** sourceId 是一次保存的幂等标识，重试相同保存不重复追加历史。 */
public record MistakeReview(String id, String mistakeId, String sourceId, String sourceSessionId,
        String createdAt, MistakeDraft draft) {}
