package com.gode.domain.learning.mistake.adapter.repository;

import com.gode.domain.learning.mistake.model.*;
import java.util.Optional;

public interface IMistakeBookRepository {
    Optional<MistakeEntry> find(String owner, String id);
    Optional<MistakeEntry> findByProblem(String owner, String slug);
    Optional<MistakeReview> findReview(String owner, String sourceId);
    MistakePage page(String owner, String status, String keyword, int offset, int limit);
    MistakeDetail detail(String owner, String id, int offset, int limit);
    /** 主记录与新复盘在同一事务保存。 */
    void save(MistakeEntry entry, MistakeReview review);
    void update(MistakeEntry entry);
    void delete(String owner, String id);
}
