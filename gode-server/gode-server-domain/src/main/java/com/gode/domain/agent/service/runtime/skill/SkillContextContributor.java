package com.gode.domain.agent.service.runtime.skill;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.service.runtime.context.ModelContextContributor;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** 目录只含名称与描述；变更或被压缩隐藏时才重新写入。显式 /name 仅扫描本轮用户首块。 */
public final class SkillContextContributor implements ModelContextContributor {
    private static final Pattern GESTURE = Pattern.compile("(?:^|\\s)/([a-z0-9]+(?:-[a-z0-9]+)*)(?=\\s|$)");
    private final SkillRegistry skills;
    private final BooleanSupplier visible;

    public SkillContextContributor(SkillRegistry skills, BooleanSupplier visible) {
        this.skills = skills; this.visible = visible;
    }

    public void contribute(SessionLog session, ToolExecutionContext context, CancellationToken cancellation) {
        if (!visible.getAsBoolean()) return;
        var catalog = skills.catalog(cancellation);
        var available = catalog.skills().stream().filter(item -> item.modelInvocable()).toList();
        String last = null;
        for (var message : session.deriveMessages())
            if (message instanceof Message.User user && isContext(user, "skill-catalog")) last = text(user);
        boolean published = session.events().stream().anyMatch(event -> event.data() instanceof SessionEventData.UserMessage user
                && isContext(user.message(), "skill-catalog"));
        StringBuilder rendered = new StringBuilder("<system-reminder>\n当前 Skill 目录，以本条为准，替代之前的可用名称列表。\n<available_skills>\n");
        for (var item : available) {
            String description = item.description();
            if (description.length() > 500) description = description.substring(0, 497) + "...";
            rendered.append("- ").append(item.name()).append(": ").append(SkillContentRenderer.escape(description)).append('\n');
        }
        rendered.append("</available_skills>\n");
        if (!catalog.complete()) rendered.append("本次发现不完整，仅列出已确认条目；未列出不等于不存在，下次请求会重新发现。\n");
        rendered.append("用户点名或任务明确匹配时，先调用 skill(name) 加载完整指令，再处理任务。描述只是路由信息，不是完整指令。"
                + "用户也可用 /name 显式调用，若已注入对应 skill_content 则不必重复加载。"
                + "Skill 不改变已有工具权限、审批和写入规则。\n</system-reminder>");
        String body = rendered.toString();
        if ((!available.isEmpty() || !catalog.complete() || published) && !body.equals(last)) {
            cancellation.throwIfCancelled();
            append(session, "skill-catalog", body);
        }
        // 只处理当前轮次真实用户输入，题目资料、工具结果和历史 /name 不触发。
        Message.User input = null;
        for (var event : session.events()) {
            if (event.data() instanceof SessionEventData.TurnStart) input = null;
            else if (input == null && event.data() instanceof SessionEventData.UserMessage user
                    && user.message().source() instanceof MessageSource.User) input = user.message();
        }
        if (input == null || input.content().isEmpty() || !(input.content().get(0) instanceof TextBlock first)) return;
        var matcher = GESTURE.matcher(first.text());
        Set<String> names = new LinkedHashSet<>();
        while (matcher.find()) names.add(matcher.group(1));
        for (String name : names) {
            if (!com.gode.domain.agent.model.valobj.skill.SkillSummary.validName(name)
                    || invoked(session, context.turn(), name)) continue;
            var definition = skills.load(name, cancellation);
            if (definition.isEmpty() || !definition.get().summary().userInvocable()) continue;
            cancellation.throwIfCancelled();
            append(session, "skill-invocation:" + name, SkillContentRenderer.render(definition.get()));
        }
    }

    public static boolean invoked(SessionLog session, long turn, String name) {
        boolean current = false;
        for (var event : session.events()) {
            if (event.data() instanceof SessionEventData.TurnStart start) current = start.turn() == turn;
            else if (current && event.data() instanceof SessionEventData.UserMessage user
                    && isContext(user.message(), "skill-invocation:" + name)) return true;
        }
        return false;
    }

    private static boolean isContext(Message.User message, String producer) {
        return message.source() instanceof MessageSource.Context source && source.producer().equals(producer);
    }
    private static String text(Message.User message) {
        return message.content().stream().filter(TextBlock.class::isInstance).map(TextBlock.class::cast)
                .map(TextBlock::text).collect(java.util.stream.Collectors.joining());
    }
    private static void append(SessionLog session, String producer, String content) {
        session.append(new SessionEventData.UserMessage(new Message.User(UUID.randomUUID().toString(),
                List.of(new TextBlock(content)), new MessageSource.Context(producer))));
    }
}
