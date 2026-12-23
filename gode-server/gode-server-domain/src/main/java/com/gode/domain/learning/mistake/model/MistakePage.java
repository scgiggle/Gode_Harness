package com.gode.domain.learning.mistake.model;

import java.util.List;

public record MistakePage(List<MistakeEntry> rows, long total, int nextOffset, boolean hasMore) {}
