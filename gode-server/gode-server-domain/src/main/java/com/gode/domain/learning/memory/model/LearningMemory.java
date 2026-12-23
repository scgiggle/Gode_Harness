package com.gode.domain.learning.memory.model;

/** 只记录用户明确表达的学习事实，保留来源以便核对。 */
public record LearningMemory(String id, String type, String content, String sessionId, String updatedAt) {}
