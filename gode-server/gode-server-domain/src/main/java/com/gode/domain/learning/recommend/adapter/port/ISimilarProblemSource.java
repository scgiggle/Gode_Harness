package com.gode.domain.learning.recommend.adapter.port;

import java.util.List;

/** 按力扣官方顺序返回相似题；请求失败与官方空列表分别处理。 */
@FunctionalInterface
public interface ISimilarProblemSource {
    record SimilarProblem(String slug, String title, String difficulty) {}
    List<SimilarProblem> similar(String slug) throws Exception;
}
