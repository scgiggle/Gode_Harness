package com.gode.domain.learning.mistake.service;

import com.gode.domain.learning.mistake.adapter.repository.IMistakeBookRepository;
import com.gode.domain.learning.mistake.model.*;
import java.time.Instant;
import java.util.UUID;

/** 学习业务规则；不依赖 HTTP、模型协议、Cookie 或桌面页面。 */
public final class MistakeBookService {
    private final IMistakeBookRepository repository;
    public MistakeBookService(IMistakeBookRepository repository) { this.repository = repository; }
    public synchronized MistakeEntry save(String owner, MistakeDraft draft, String sourceId, String sessionId) {
        owner(owner);
        MistakeDraft.required(sourceId, "sourceId", 160);
        if (sessionId != null && !sessionId.isEmpty()) MistakeDraft.required(sessionId, "sessionId", 64);
        var existingReview = repository.findReview(owner, sourceId);
        if (existingReview.isPresent()) {
            if (!existingReview.get().draft().equals(draft)) throw new IllegalArgumentException("保存标识已被其他内容使用，请刷新后重试");
            return getEntry(owner, existingReview.get().mistakeId());
        }
        MistakeEntry previous = repository.findByProblem(owner, draft.problemSlug()).orElse(null);
        String now = Instant.now().toString(), id = previous == null ? UUID.randomUUID().toString() : previous.id();
        MistakeEntry entry = new MistakeEntry(id, owner, draft.problemSlug(), draft.problemId(), draft.title(),
                draft.difficulty(), draft.tags(), draft.errorSummary(), MistakeEntry.PENDING,
                previous == null ? 0 : previous.reviewCount(), now, previous == null ? now : previous.createdAt(), now);
        repository.save(entry, new MistakeReview(UUID.randomUUID().toString(), id, sourceId, sessionId == null ? "" : sessionId, now, draft));
        return entry;
    }
    public MistakePage list(String owner, String status, String keyword, int offset) {
        owner(owner); page(offset);
        if (status != null && !status.isEmpty() && !MistakeEntry.validStatus(status)) throw new IllegalArgumentException("错题状态错误");
        String search = keyword == null ? "" : keyword.strip();
        if (search.length() > 200) throw new IllegalArgumentException("搜索内容过长");
        return repository.page(owner, status == null ? "" : status, search, offset, 20);
    }
    public MistakeDetail get(String owner, String id, int offset) {
        getEntry(owner, id); page(offset); return repository.detail(owner, id, offset, 20);
    }
    public synchronized MistakeEntry setStatus(String owner, String id, String status) {
        if (!MistakeEntry.validStatus(status)) throw new IllegalArgumentException("错题状态错误");
        MistakeEntry old = getEntry(owner, id);
        if (old.status().equals(status)) return old;
        String now = Instant.now().toString();
        int count = old.reviewCount();
        if (MistakeEntry.MASTERED.equals(status)) count = Math.addExact(count, 1);
        MistakeEntry next = new MistakeEntry(old.id(), owner, old.problemSlug(), old.problemId(), old.title(), old.difficulty(), old.tags(),
                old.errorSummary(), status, count, MistakeEntry.MASTERED.equals(status) ? null : now, old.createdAt(), now);
        repository.update(next); return next;
    }
    public synchronized void delete(String owner, String id) { getEntry(owner, id); repository.delete(owner, id); }
    private MistakeEntry getEntry(String owner, String id) {
        owner(owner);
        if (id == null || !id.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("错题编号错误");
        return repository.find(owner, id).orElseThrow(() -> new IllegalArgumentException("错题不存在或不属于当前账号"));
    }
    public static String owner(String owner) {
        if (owner == null || !owner.matches("local|leetcode:[A-Za-z0-9_-]{1,240}")) throw new IllegalArgumentException("学习账号标识错误");
        return owner;
    }
    private static void page(int offset) { if (offset < 0 || offset > 1000000) throw new IllegalArgumentException("分页参数错误"); }
}
