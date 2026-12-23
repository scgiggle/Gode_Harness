package com.gode.infrastructure.adapter.telemetry.modelcall;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.gode.domain.agent.model.valobj.llm.*;
import java.time.Instant;
import java.util.*;

/** 单次调用的内存快照；与同一会话的其他步骤、重试和子 Agent 分离。 */
public final class ModelCallCapture {
    public record Link(String id, String file, String status, boolean truncated, boolean redacted, String inputFormat) {}
    private final LocalModelCallRecords owner;
    private final ObjectNode metadata;
    private final String id = UUID.randomUUID().toString();
    private JsonNode request;
    private JsonNode output;
    private String format = "normalized-request";
    private boolean truncated, redacted, finished;
    private final Map<Integer, ObjectNode> partial = new TreeMap<>();
    private int partialCharacters;

    ModelCallCapture(LocalModelCallRecords owner, String traceId, String spanId, boolean sampled, String role,
            String purpose, int attempt, GenerateOptions input) {
        this.owner = owner;
        metadata = owner.json.createObjectNode().put("schema", "gode-model-call/v1").put("id", id)
                .put("traceId", traceId).put("spanId", spanId).put("sampled", sampled)
                .put("agentRole", role).put("purpose", purpose).put("attempt", attempt)
                .put("startedAt", Instant.now().toString());
        normalized(input);
    }
    public synchronized void normalized(GenerateOptions input) {
        if (finished || format.equals("chat-completions")) return;
        metadata.put("sessionId", input.sessionId()).put("provider", input.provider()).put("model", input.model());
        ObjectNode body = owner.json.createObjectNode().put("provider", input.provider()).put("model", input.model())
                .put("maxTokens", input.maxTokens()).put("reasoningEffort", input.reasoningEffort());
        body.set("temperature", owner.json.valueToTree(input.temperature()));
        body.set("stop", owner.json.valueToTree(input.stop()));
        ArrayNode messages = body.putArray("messages");
        for (Message message : input.messages()) {
            if (messages.size() >= 1024) { truncated = true; break; }
            ObjectNode item = messages.addObject().put("id", message.id()).put("role", message.role());
            item.set("content", blocks(message.content()));
            if (message instanceof Message.ToolResult tool) item.put("toolCallId", tool.toolCallId()).put("isError", tool.isError());
        }
        ArrayNode tools = body.putArray("tools");
        for (ToolSchema tool : input.tools()) {
            if (tools.size() >= 256) { truncated = true; break; }
            tools.addObject().put("name", tool.name()).put("description", tool.description()).set("parameters", tool.parameters());
        }
        request = sanitize(body);
    }
    public synchronized void wire(JsonNode body) {
        if (finished) return;
        request = sanitize(body); format = "chat-completions";
    }
    public synchronized void chunk(StreamChunk chunk) {
        if (finished || output != null) return;
        if (chunk instanceof StreamChunk.BlockEnd end && !partial.containsKey(end.index())) {
            if (end.block() instanceof TextBlock text) chunk(new StreamChunk.TextDelta(end.index(), text.text()));
            else if (end.block() instanceof ReasoningBlock reasoning) chunk(new StreamChunk.ReasoningDelta(end.index(), reasoning.text()));
            else if (end.block() instanceof ToolCallBlock tool) chunk(new StreamChunk.ToolCallDelta(end.index(), tool.id(), tool.name(), tool.arguments()));
            return;
        }
        int index; String field, value, type;
        if (chunk instanceof StreamChunk.TextDelta text) {
            index = text.index(); field = "text"; value = text.text(); type = "text";
        } else if (chunk instanceof StreamChunk.ReasoningDelta reasoning) {
            index = reasoning.index(); field = "text"; value = reasoning.text(); type = "reasoning";
        } else if (chunk instanceof StreamChunk.ToolCallDelta tool) {
            index = tool.index(); field = "arguments"; value = tool.argumentsDelta(); type = "tool-call";
        } else return;
        if (partial.size() >= 128 && !partial.containsKey(index)) { truncated = true; return; }
        int cap = Math.min(32768, owner.settings.maxBytes() / 8);
        int take = Math.min(value.length(), Math.max(0, cap - partialCharacters));
        if (take < value.length()) truncated = true;
        ObjectNode block = partial.computeIfAbsent(index, ignored -> owner.json.createObjectNode().put("type", type));
        if (chunk instanceof StreamChunk.ToolCallDelta tool) {
            if (tool.id() != null) block.put("id", tool.id().substring(0, Math.min(128, tool.id().length())));
            if (tool.name() != null) block.put("name", tool.name().substring(0, Math.min(128, tool.name().length())));
        }
        if (take > 0) { block.put(field, block.path(field).asText("") + value.substring(0, take)); partialCharacters += take; }
    }
    public synchronized void result(LlmCallResult result) {
        if (finished) return;
        ObjectNode value = owner.json.createObjectNode().put("finishReason", result.finish().kind())
                .put("partial", result.finish() instanceof FinishReason.Error || result.finish() instanceof FinishReason.Aborted);
        value.set("content", blocks(result.content()));
        if (result.usage() != null) value.set("usage", owner.json.valueToTree(result.usage()));
        output = sanitize(value); partial.clear();
    }
    public synchronized Link finish(String outcome, String errorType, TokenUsage usage) {
        if (finished) throw new IllegalStateException("Model record already finalized");
        finished = true;
        ObjectNode data = metadata.deepCopy().put("finishedAt", Instant.now().toString()).put("outcome", outcome)
                .put("errorType", errorType).put("requestFormat", format)
                .put("requestStage", format.equals("chat-completions") ? "encoded" : "assembled");
        data.set("request", request);
        if (output == null) {
            ObjectNode value = owner.json.createObjectNode().put("partial", true);
            ArrayNode content = value.putArray("content"); partial.values().forEach(content::add);
            if (usage != null) value.set("usage", owner.json.valueToTree(usage));
            output = sanitize(value);
        }
        data.set("output", output);
        data.put("truncated", truncated).put("redacted", redacted);
        try {
            byte[] bytes = owner.json.writerWithDefaultPrettyPrinter().writeValueAsBytes(data);
            if (bytes.length > owner.settings.maxBytes()) {
                truncated = true;
                // 最终字节限制兜底：仍保存有效 JSON 和显式预览，不伪装成完整请求。
                int preview = owner.settings.maxBytes() / 32;
                String inputText = request.toString(), outputText = output.toString();
                data.set("request", owner.json.createObjectNode().put("preview", inputText.substring(0, Math.min(preview, inputText.length()))));
                data.set("output", owner.json.createObjectNode().put("preview", outputText.substring(0, Math.min(preview, outputText.length()))));
                data.put("truncated", true);
                bytes = owner.json.writerWithDefaultPrettyPrinter().writeValueAsBytes(data);
                if (bytes.length > owner.settings.maxBytes()) return link("capture_error");
            }
            return link(owner.enqueue(id, bytes));
        } catch (java.io.IOException failure) { return link("capture_error"); }
        finally { partial.clear(); request = null; output = null; }
    }
    private Link link(String status) {
        return new Link(id, owner.settings.directory().resolve(id + ".json").toString(), status, truncated, redacted, format);
    }
    private JsonNode sanitize(JsonNode value) {
        var snapshot = ModelCallSnapshotSanitizer.copy(owner.json, value, (owner.settings.maxBytes() - 8192) / 2);
        truncated |= snapshot.truncated(); redacted |= snapshot.redacted(); return snapshot.value();
    }
    private ArrayNode blocks(List<ContentBlock> blocks) {
        ArrayNode result = owner.json.createArrayNode();
        for (ContentBlock block : blocks) {
            if (result.size() >= 1024) { truncated = true; break; }
            ObjectNode item = result.addObject().put("type", block.type());
            if (block instanceof TextBlock text) item.put("text", text.text());
            else if (block instanceof ReasoningBlock reasoning) item.put("text", reasoning.text());
            else if (block instanceof ToolCallBlock tool) item.put("id", tool.id()).put("name", tool.name()).put("arguments", tool.arguments());
        }
        return result;
    }
}
