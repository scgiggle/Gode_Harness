package com.gode.infrastructure.adapter.llm.chatcompletions;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatCompletionsUsageDecoderTest {
    final ObjectMapper json = new ObjectMapper();
    final ChatCompletionsUsageDecoder decoder = new ChatCompletionsUsageDecoder(true);

    @Test void standardCacheReadDoesNotRequireUnsupportedCacheWriteField() throws Exception {
        var usage = decoder.decode(json.readTree("""
                {"prompt_tokens":100,"completion_tokens":20,"total_tokens":120,
                 "prompt_tokens_details":{"cached_tokens":60},"completion_tokens_details":{"reasoning_tokens":5}}
                """)).orElseThrow();
        assertEquals(40, usage.inputTokens());
        assertEquals(60L, usage.cacheReadTokens());
        assertNull(usage.cacheWriteTokens());
        assertEquals(5L, usage.reasoningTokens());
        assertEquals(120L, usage.totalTokens());
    }

    @Test void deepSeekTopLevelCountsAreNormalized() throws Exception {
        var usage = decoder.decode(json.readTree("""
                {"prompt_tokens":100,"completion_tokens":20,"prompt_cache_hit_tokens":60,"prompt_cache_miss_tokens":40}
                """)).orElseThrow();
        assertEquals(40, usage.inputTokens());
        assertEquals(60L, usage.cacheReadTokens());
        assertNull(usage.reasoningTokens());
    }

    @Test void absentUsageAbsentCacheAndExplicitZeroAreDifferent() throws Exception {
        assertTrue(decoder.decode(null).isEmpty());
        var missing = decoder.decode(json.readTree("{\"prompt_tokens\":10,\"completion_tokens\":2}")).orElseThrow();
        assertNull(missing.cacheReadTokens());
        assertEquals(10, missing.inputTokens());
        var zero = decoder.decode(json.readTree("{\"prompt_tokens\":10,\"completion_tokens\":2,\"prompt_tokens_details\":{\"cached_tokens\":0}}")).orElseThrow();
        assertEquals(0L, zero.cacheReadTokens());
        assertTrue(new ChatCompletionsUsageDecoder(false).decode(json.readTree("{\"prompt_tokens\":10,\"completion_tokens\":2}")).isEmpty());
    }

    @Test void rejectsImpossibleCacheAndReasoningCounts() {
        for (String text : new String[]{
                "{\"prompt_tokens\":10,\"completion_tokens\":2,\"prompt_cache_hit_tokens\":20}",
                "{\"prompt_tokens\":10,\"completion_tokens\":2,\"prompt_cache_hit_tokens\":5,\"prompt_cache_miss_tokens\":6}",
                "{\"prompt_tokens\":10,\"completion_tokens\":2,\"completion_tokens_details\":{\"reasoning_tokens\":3}}"}) {
            assertThrows(IllegalArgumentException.class, () -> decoder.decode(json.readTree(text)));
        }
    }
}
