package com.gode.domain.catalog.service;

import com.gode.domain.catalog.model.CatalogProblem;
import com.gode.domain.catalog.model.CatalogProblem.*;
import com.gode.domain.catalog.port.ProblemCatalogSource;
import com.gode.domain.catalog.port.ProblemCatalogStore;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Publish a new directory only after every page has been fetched and persisted successfully. */
public final class ProblemCatalogService implements AutoCloseable {
    private final ProblemCatalogSource source;
    private final ProblemCatalogStore store;
    private final ExecutorService syncWorker = Executors.newSingleThreadExecutor();
    private volatile Snapshot snapshot;
    private volatile Status status;
    private final ConcurrentHashMap<String, CompletableFuture<Detail>> detailRequests = new ConcurrentHashMap<>();

    public ProblemCatalogService(ProblemCatalogSource source, ProblemCatalogStore store) {
        this.source = source;
        this.store = store;
        snapshot = store.load();
        status = state("idle", 0, snapshot.problems().size(), null);
    }

    private Status state(String state, int fetched, int total, String error) {
        return new Status("gode-catalog", state, fetched, total, snapshot.problems().size(), snapshot.updatedAt(), error);
    }

    public Status status() { return status; }
    public List<CatalogProblem> problems() { return snapshot.problems(); }

    public synchronized Status sync() {
        if (status.state().equals("running")) return status;
        status = state("running", 0, 0, null);
        syncWorker.execute(() -> {
            try {
                LinkedHashMap<String, CatalogProblem> next = new LinkedHashMap<>();
                int skip = 0, total = -1;
                while (total < 0 || skip < total) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    Page page = source.fetchPage(skip, 100);
                    if (total < 0) total = page.total();
                    if (total <= 0 || total > 30000 || page.total() != total || page.problems().isEmpty())
                        throw new IllegalStateException("题库分页数据不完整，请重试同步");
                    for (CatalogProblem item : page.problems()) {
                        if (next.putIfAbsent(item.slug(), item) != null)
                            throw new IllegalStateException("题库分页重复，请重试同步");
                    }
                    skip += page.problems().size();
                    status = state("running", next.size(), total, null);
                    if (skip < total) Thread.sleep(250);
                }
                if (next.size() != total) throw new IllegalStateException("题库数量不一致，请重试同步");
                List<CatalogProblem> ordered = new ArrayList<>(next.values());
                ordered.sort(Comparator.comparing((CatalogProblem p) -> !p.id().matches("[0-9]+"))
                        .thenComparingLong(p -> p.id().matches("[0-9]+") ? Long.parseLong(p.id()) : Long.MAX_VALUE)
                        .thenComparing(CatalogProblem::id));
                Snapshot saved = new Snapshot(List.copyOf(ordered), Instant.now().toString());
                store.replace(saved);
                snapshot = saved;
                status = state("idle", total, total, null);
                System.out.println("[catalog] 已同步 " + total + " 道题目");
            } catch (Exception error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                status = state("failed", status.fetched(), status.total(), error.getMessage());
                System.err.println("[catalog] 同步失败，保留原目录：" + error.getMessage());
            }
        });
        return status;
    }

    public Detail detail(String slug) throws Exception {
        if (!slug.matches("[a-zA-Z0-9-]{1,180}")) throw new IllegalArgumentException("题目链接格式不正确");
        if (snapshot.problems().stream().noneMatch(p -> p.slug().equals(slug)))
            throw new NoSuchElementException("题目不在已同步的题库中");
        Optional<Detail> cached = store.findDetail(slug);
        if (cached.isPresent()) return cached.get();
        CompletableFuture<Detail> task = new CompletableFuture<>();
        CompletableFuture<Detail> existing = detailRequests.putIfAbsent(slug, task);
        if (existing != null) return existing.get();
        try {
            Detail detail = source.fetchDetail(slug);
            store.saveDetail(detail);
            task.complete(detail);
            return detail;
        } catch (Exception error) {
            task.completeExceptionally(error);
            throw error;
        } finally { detailRequests.remove(slug, task); }
    }

    @Override public void close() { syncWorker.shutdownNow(); }
}
