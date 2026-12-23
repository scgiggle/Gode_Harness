package com.gode.domain.learning.memory.adapter.repository;

import com.gode.domain.learning.memory.model.LearningMemory;
import java.util.List;

public interface ILearningMemoryRepository {
    List<LearningMemory> list(String owner);
    void save(String owner, LearningMemory memory);
    void delete(String owner, String id);
    void clear(String owner);
}
