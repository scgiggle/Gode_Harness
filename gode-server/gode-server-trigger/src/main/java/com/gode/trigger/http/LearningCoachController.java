package com.gode.trigger.http;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.learning.coach.service.SubmissionReviewService;
import com.gode.domain.learning.memory.service.LearningMemoryService;
import com.gode.domain.learning.mistake.model.MistakeDraft;
import com.gode.domain.learning.mistake.service.MistakeBookService;
import com.gode.domain.learning.recommend.service.PracticeRecommendationService;
import java.util.*;

/** 账号由 Electron 注入；生成复盘不产生错题写入。 */
public final class LearningCoachController {
    private final SubmissionReviewService reviews;
    private final PracticeRecommendationService recommendations;
    private final LearningMemoryService memories;
    private final ObjectMapper json;
    public LearningCoachController(SubmissionReviewService reviews, PracticeRecommendationService recommendations, LearningMemoryService memories, ObjectMapper json) {
        this.reviews = reviews; this.recommendations = recommendations; this.memories = memories; this.json = json;
    }
    public Object handle(String action, String owner, JsonNode body) throws Exception {
        MistakeBookService.owner(owner);
        return switch (action) {
            case "review" -> reviews.analyze(json.treeToValue(body.path("draft"), MistakeDraft.class), body.path("statusCode").asInt(), body.path("description").asText(""));
            case "recommend" -> recommendations.recommend(body.path("problemSlug").asText());
            case "memories" -> Map.of("memories", memories.list(owner));
            case "forget" -> { memories.delete(owner, body.path("id").asText()); yield Map.of("ok", true); }
            case "clear-memory" -> { memories.clear(owner); yield Map.of("ok", true); }
            default -> throw new IllegalArgumentException("学习接口不存在");
        };
    }
}
