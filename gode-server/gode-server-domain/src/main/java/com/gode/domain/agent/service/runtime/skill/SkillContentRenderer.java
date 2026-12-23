package com.gode.domain.agent.service.runtime.skill;

import com.gode.domain.agent.model.valobj.skill.SkillDefinition;

/** 元数据转义，受信任本地 Skill 正文原样保留；资源始终按需读取。 */
public final class SkillContentRenderer {
    private SkillContentRenderer() {}

    public static String render(SkillDefinition skill) {
        return "<skill_content name=\"" + skill.summary().name() + "\">\n"
                + "<skill_resources>\n来源：" + escape(skill.summary().provider())
                + "。相对资源路径以此 Skill 目录为基准；需要时调用 read_skill_resource(name, path)，不要自动读取全部参考资料。"
                + "读取脚本仅获得文本，不会执行脚本，也不会新增工具权限。\n</skill_resources>\n\n<skill_instructions>\n"
                + skill.content() + "\n</skill_instructions>\n</skill_content>";
    }

    public static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
