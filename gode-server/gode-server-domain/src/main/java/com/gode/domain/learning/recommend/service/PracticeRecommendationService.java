package com.gode.domain.learning.recommend.service;

import com.gode.domain.catalog.model.CatalogProblem;
import com.gode.domain.learning.recommend.adapter.port.ISimilarProblemSource;
import java.util.*;
import java.util.function.Supplier;

/** 官方列表供侧栏展示；有界候选集供对话模型结合用户需求选择，服务不代替模型做最终推荐。 */
public final class PracticeRecommendationService {
    public record Item(String slug, String id, String title, String difficulty) {}
    public record Result(List<Item> problems, String source) {}
    public record Candidate(String slug, String id, String title, String difficulty,
                            boolean paidOnly, List<String> tags, boolean officialSimilar, List<String> sharedTags) {}
    public record Candidates(CatalogProblem currentProblem, List<Candidate> problems, String warning) {}
    private final Supplier<List<CatalogProblem>> catalog;
    private final ISimilarProblemSource source;

    public PracticeRecommendationService(Supplier<List<CatalogProblem>> catalog, ISimilarProblemSource source) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.source = Objects.requireNonNull(source, "source");
    }

    public Result recommend(String slug) {
        if (slug == null || !slug.matches("[a-zA-Z0-9-]{1,180}")) throw new IllegalArgumentException("题目标识错误");
        List<ISimilarProblemSource.SimilarProblem> similar;
        try {
            similar = source.similar(slug);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("相似题请求已中断，请重试", interrupted);
        } catch (Exception unavailable) {
            throw new IllegalStateException("读取力扣相似题失败，请稍后重试", unavailable);
        }
        Map<String, CatalogProblem> indexed = new HashMap<>();
        catalog.get().forEach(problem -> indexed.put(problem.slug(), problem));
        List<Item> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var problem : similar) {
            if (!seen.add(problem.slug())) continue;
            var local = indexed.get(problem.slug());
            items.add(new Item(problem.slug(), local == null ? "" : local.id(), problem.title(), problem.difficulty()));
        }
        return new Result(List.copyOf(items), "leetcode-similar");
    }

    /** 候选最多 12 道，包含官方关系与标签交集；所有题都存在于本地题库，可以在工作台打开。 */
    public Candidates candidates(String slug) {
        if (slug == null || !slug.matches("[a-zA-Z0-9-]{1,180}")) throw new IllegalArgumentException("题目标识错误");
        var all = List.copyOf(catalog.get());
        var current = all.stream().filter(p -> p.slug().equals(slug)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("当前题目不在本地题库，请先同步题库"));
        var indexed = new HashMap<String, CatalogProblem>();
        all.forEach(p -> indexed.put(p.slug(), p));
        var selected = new LinkedHashMap<String, CatalogProblem>();
        var official = new HashSet<String>();
        String warning = null;
        try {
            for (var item : source.similar(slug)) {
                if (item.slug().equals(slug)) continue;
                official.add(item.slug());
                if (selected.size() < 6 && indexed.containsKey(item.slug())) selected.putIfAbsent(item.slug(), indexed.get(item.slug()));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("相似题请求已中断", interrupted);
        } catch (Exception unavailable) {
            warning = "官方相似题查询失败，本次仅以题库标签交集作为相似依据，请如实说明。";
        }
        Set<String> topics = new HashSet<>();
        current.tags().forEach(tag -> topics.add(tag.slug()));
        // 按交集召回，并保留不同难度的候选，最终排序与推荐理由交给模型。
        var related = all.stream().filter(p -> !p.slug().equals(slug) && !selected.containsKey(p.slug()))
                .filter(p -> p.tags().stream().anyMatch(t -> topics.contains(t.slug())))
                .sorted(Comparator.comparingLong((CatalogProblem p) -> p.tags().stream().filter(t -> topics.contains(t.slug())).count())
                        .reversed().thenComparing(CatalogProblem::slug)).toList();
        for (String difficulty : List.of("简单", "中等", "困难")) {
            related.stream().filter(p -> p.difficulty().equals(difficulty)).limit(2)
                    .forEach(p -> { if (selected.size() < 12) selected.putIfAbsent(p.slug(), p); });
        }
        for (var problem : related) {
            if (selected.size() >= 12) break;
            selected.putIfAbsent(problem.slug(), problem);
        }
        var items = selected.values().stream().map(p -> new Candidate(p.slug(), p.id(), p.title(), p.difficulty(),
                p.paidOnly(), p.tags().stream().map(CatalogProblem.Tag::name).toList(), official.contains(p.slug()),
                p.tags().stream().filter(t -> topics.contains(t.slug())).map(CatalogProblem.Tag::name).toList())).toList();
        return new Candidates(current, items, warning);
    }
}
