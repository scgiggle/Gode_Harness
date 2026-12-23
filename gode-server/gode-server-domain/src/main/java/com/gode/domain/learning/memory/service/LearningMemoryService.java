package com.gode.domain.learning.memory.service;

import com.gode.domain.learning.memory.adapter.repository.ILearningMemoryRepository;
import com.gode.domain.learning.memory.model.LearningMemory;
import com.gode.domain.learning.mistake.service.MistakeBookService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** 规则提取 + 相关性检索。不会从模型猜测、代码或一次失败推断用户能力。 */
public final class LearningMemoryService {
    private static final List<String> TOPICS = List.of("哈希", "双指针", "滑动窗口", "二分", "动态规划", "回溯", "递归", "链表", "树", "图", "边界", "复杂度", "数组", "字符串", "栈", "堆", "贪心");
    private final ILearningMemoryRepository repository;
    public LearningMemoryService(ILearningMemoryRepository repository) { this.repository = repository; }
    public List<LearningMemory> list(String owner) { return repository.list(MistakeBookService.owner(owner)); }
    public void delete(String owner, String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("记忆编号错误");
        repository.delete(MistakeBookService.owner(owner), id);
    }
    public void clear(String owner) { repository.clear(MistakeBookService.owner(owner)); }
    public synchronized boolean record(String owner, String question, String sessionId) {
        MistakeBookService.owner(owner);
        boolean changed = false;
        // 忽略代码块、引用和长段粘贴内容，只分析本轮用户原始问题。
        String plain = question.replaceAll("(?s)```.*?```", "");
        for (String raw : plain.split("[。！？!?\\n]")) {
            String s = raw.strip();
            if (s.length() < 4 || s.length() > 240 || s.startsWith(">") || s.contains("`")) continue;
            if (Pattern.compile("假设|如果|是否|是不是|不是|并非|他说|例如|比如|示例|吗|[{};<>]").matcher(s).find()) continue;
            String type = null, key = null;
            boolean topic = TOPICS.stream().anyMatch(s::contains);
            if (Pattern.compile("以后|默认|我习惯|我更喜欢|我偏好|记住").matcher(s).find()
                    && Pattern.compile("中文|英文|Java|java|Python|python|C\\+\\+|提示|引导|完整代码|答案|解释|举例").matcher(s).find()) {
                type = "preference";
                key = s.matches(".*(?:Java|java|Python|python|C\\+\\+).*提示.*") ? s
                        : s.matches(".*(?:Java|java|Python|python|C\\+\\+).*") ? "coding-language"
                        : s.matches(".*(?:中文|英文).*") ? "response-language"
                        : s.matches(".*(?:提示|引导|答案|完整代码).*") ? "guidance-style" : s;
            } else if (topic && Pattern.compile("我.{0,12}(?:总是|经常|容易|反复).{0,20}(?:忘|错|漏|越界|混淆)").matcher(s).find()) {
                type = "common_mistake"; key = s;
            } else if (topic && Pattern.compile("我.{0,12}(?:不懂|不理解|不熟悉|不会|薄弱|不擅长|还没掌握)").matcher(s).find()) {
                type = "knowledge_gap"; key = s;
            }
            if (type != null) {
                repository.save(owner, new LearningMemory(
                    UUID.nameUUIDFromBytes((type + ":" + key).getBytes(StandardCharsets.UTF_8)).toString(),
                    type, s, sessionId, Instant.now().toString()));
                changed = true;
            }
        }
        return changed;
    }
    public String relevant(String owner, String query) {
        return list(owner).stream().filter(m -> m.type().equals("preference") || TOPICS.stream().anyMatch(t -> query.contains(t) && m.content().contains(t)))
                .sorted(Comparator.comparingInt((LearningMemory m) -> m.type().equals("preference") ? 1 : 0)
                        .thenComparing(LearningMemory::updatedAt).reversed())
                .limit(5).map(m -> "- [" + m.type() + "] " + m.content()).collect(java.util.stream.Collectors.joining("\n"));
    }
}
