package com.gode.domain.learning.mistake.model;

import java.util.List;

public record MistakeDetail(MistakeEntry entry, List<MistakeReview> reviews, long total,
        int nextOffset, boolean hasMore) {}
