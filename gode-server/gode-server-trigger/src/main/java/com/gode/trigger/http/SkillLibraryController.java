package com.gode.trigger.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.model.valobj.skill.SkillSummary;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.skill.SkillRegistry;

/** Skill 库管理；沿用相同目录优先级，不把正文装入列表，也不写入聊天日志。 */
public final class SkillLibraryController {
    private final SkillRegistry skills;

    public SkillLibraryController(SkillRegistry skills) { this.skills = skills; }

    public Object handle(String action, JsonNode body) {
        var cancellation = new CancellationSource();
        return switch (action) {
            case "list" -> {
                if (body.size() != 0) throw new IllegalArgumentException("Skill 列表不接受参数");
                yield skills.libraryCatalog(cancellation.token());
            }
            case "get", "enable", "disable", "remove" -> {
                if (body.size() != 1 || !body.path("name").isTextual() || !SkillSummary.validName(body.path("name").asText()))
                    throw new IllegalArgumentException("需要准确的 Skill name");
                String name = body.path("name").asText();
                if (action.equals("remove")) { skills.remove(name, cancellation.token()); yield java.util.Map.of("ok", true); }
                if (!action.equals("get")) {
                    skills.setEnabled(name, action.equals("enable"), cancellation.token());
                    yield java.util.Map.of("ok", true);
                }
                yield skills.inspect(name, cancellation.token())
                        .orElseThrow(() -> new IllegalArgumentException("Skill 已移除或暂不可用，请刷新列表"));
            }
            default -> throw new IllegalArgumentException("未知 Skill 库操作");
        };
    }
}
