package com.gode.domain.workbench.plugin.model.valobj;

import java.util.Objects;
import java.util.List;

/** 可安装的 UI 插件包；API 版本、插槽和源码大小是领域约束。 */
public record PluginBundle(int apiVersion, String id, String title, String description, String icon,
        String slot, int height, String html, String css, String javascript) {
    public static final List<String> SLOTS = List.of(
            "chat.composer", "editor.footer", "editor.tab", "workbench.floating");
    public PluginBundle {
        requireId(id);
        if (apiVersion != 1) throw new IllegalArgumentException("插件 apiVersion 必须为 1");
        if (title == null || title.isBlank() || title.length() > 60)
            throw new IllegalArgumentException("插件标题需为 1–60 字符");
        description = Objects.requireNonNullElse(description, "");
        if (description.length() > 300) throw new IllegalArgumentException("插件简介不能超过 300 字符");
        icon = PluginIconSvg.normalize(icon);
        if (!SLOTS.contains(slot)) throw new IllegalArgumentException("支持的插槽：" + String.join("、", SLOTS));
        int maxHeight = "editor.tab".equals(slot) || "workbench.floating".equals(slot) ? 720 : 360;
        if (height < 60 || height > maxHeight)
            throw new IllegalArgumentException("当前插槽的插件高度需在 60–" + maxHeight + " 像素之间");
        html = Objects.requireNonNullElse(html, "");
        css = Objects.requireNonNullElse(css, "");
        javascript = Objects.requireNonNullElse(javascript, "");
        if (html.isBlank()) throw new IllegalArgumentException("插件 html 不能为空");
        if ((long) html.length() + css.length() + javascript.length() > 128_000)
            throw new IllegalArgumentException("插件源码总长度不能超过 128000 字符");
    }

    public static void requireId(String id) {
        if (id == null || !id.matches("[a-z][a-z0-9-]{0,63}"))
            throw new IllegalArgumentException("插件 id 需为小写字母开头的字母、数字或横线，最多 64 字符");
    }
}
