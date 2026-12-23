package com.gode.infrastructure.adapter.workbench.plugin.tool;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.workbench.plugin.model.valobj.PluginBundle;
import com.gode.domain.workbench.plugin.model.valobj.PluginIconSvg;
import com.gode.domain.workbench.plugin.service.WorkbenchPluginService;
import java.util.*;
import java.util.concurrent.*;

/** Agent 工具适配器：将模型参数转换为领域操作，不向领域层传递工具协议。 */
public final class WorkbenchPluginTool implements RuntimeTool, HarnessPlugin {
    @Override public boolean isConcurrencySafe(com.fasterxml.jackson.databind.JsonNode args) { return java.util.Set.of("describe", "list", "get").contains(args.path("action").asText()); }
    private final WorkbenchPluginService service;
    private final ObjectMapper json;
    private final ToolSchema schema;

    public WorkbenchPluginTool(WorkbenchPluginService service, ObjectMapper json) {
        this.service = service;
        this.json = json;
        var parameters = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var props = parameters.putObject("properties");
        var action = props.putObject("action").put("type", "string");
        action.putArray("enum").add("describe").add("list").add("get").add("install").add("enable").add("disable").add("remove");
        props.putObject("id").put("type", "string").put("description", "已有插件 ID，get/enable/disable/remove 必填");
        var bundle = props.putObject("bundle").put("type", "object").put("additionalProperties", false);
        var fields = bundle.putObject("properties");
        fields.putObject("apiVersion").put("type", "integer").put("const", 1);
        for (String key : List.of("id", "title", "description", "slot", "html", "css", "javascript"))
            fields.putObject(key).put("type", "string");
        fields.putObject("icon").put("type", "string").put("maxLength", PluginIconSvg.MAX_LENGTH)
                .put("pattern", "^\\s*<svg[\\s>]")
                .put("description", "为此插件亲自绘制 SVG 图标，提交完整 <svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 64 64\">...</svg> 字符串；用图形和明确配色表达功能，不填图标名、URL 或 Markdown。修改插件时保留图标，或按用户要求重绘。");
        var slots = ((com.fasterxml.jackson.databind.node.ObjectNode) fields.get("slot")).putArray("enum");
        PluginBundle.SLOTS.forEach(slots::add);
        fields.putObject("height").put("type", "integer").put("minimum", 60).put("maximum", 720)
                .put("description", "聊天/编辑器底部为60–360px；悬浮窗口为初始内容高度60–720px；独立标签页填合理默认值，实际撑满编辑区。使用响应式布局。");
        var required = bundle.putArray("required");
        List.of("apiVersion", "id", "title", "description", "icon", "slot", "height", "html", "css", "javascript").forEach(required::add);
        parameters.putArray("required").add("action");
        schema = new ToolSchema("workbench_plugin", "在当前工作台创建、修改和管理可交互的界面插件。用户要求面板、小组件、番茄钟等时使用此工具实际安装，不能只返回代码。"
                + "先 describe 获取插槽与 SDK 规范，再 install 提交完整 bundle。同 id 安装替换旧版本。list/get 查询源码及客户端运行错误，修改后重新安装。"
                + "创建插件时自行绘制与功能匹配的彩色 SVG 放入 icon，插件库直接显示此图；不能用现成图标名称代替。"
                + "只有 runtime.status=active 才表示页面已启动插件；waiting-client 仅表示已保存、等待页面加载。插件不能执行 Java 或访问 Cookie、文件、网络。", parameters);
    }

    @Override public String id() { return "workbench-plugin-tools"; }
    @Override public void apply(PluginContext context) { context.register(this); }
    @Override public ToolSchema schema() { return schema; }
    @Override public boolean isAvailable(ToolExecutionContext context) { return true; }
    @Override public void validateArguments(JsonNode args) {
        if (args == null || !args.isObject() || !args.path("action").isTextual())
            throw new IllegalArgumentException("需要 action 字符串");
        args.fieldNames().forEachRemaining(key -> {
            if (!Set.of("action", "id", "bundle").contains(key)) throw new IllegalArgumentException("不支持参数：" + key);
        });
    }

    @Override public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args,
            ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        try {
            Object result = switch (args.path("action").asText()) {
                case "describe" -> specification();
                case "list" -> service.list();
                case "get" -> Map.of("plugin", service.get(id(args)), "catalog", service.list());
                case "install" -> service.install(json.treeToValue(args.path("bundle"), PluginBundle.class));
                case "enable" -> service.setEnabled(id(args), true);
                case "disable" -> service.setEnabled(id(args), false);
                case "remove" -> { service.remove(id(args)); yield Map.of("removed", true); }
                default -> throw new IllegalArgumentException("不支持的插件操作");
            };
            return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of(new TextBlock(json.writeValueAsString(result)))));
        } catch (Exception failure) {
            Throwable cause = failure;
            while (cause.getCause() != null) cause = cause.getCause();
            String message = cause instanceof IllegalArgumentException ? cause.getMessage()
                    : "插件操作失败，请检查 bundle 格式或后端插件目录权限";
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("PLUGIN_OPERATION_FAILED", message));
        }
    }

    private static String id(JsonNode args) {
        String id = args.path("id").asText("");
        PluginBundle.requireId(id);
        return id;
    }

    public static Map<String, Object> specification() {
        return Map.of("apiVersion", 1, "slots", Map.of(
                "chat.composer", "聊天输入框上方，适合计时器、提醒、小型操作，宽度约 300–500px",
                "editor.footer", "编辑器下方独立区域，适合学习面板和可视化",
                "editor.tab", "中间编辑区的独立标签页，适合大型算法实验台与可视化。安装后自动打开，可与代码页切换、关闭、从插件库重新打开。实际宽高随编辑区变化，使用响应式布局。",
                "workbench.floating", "应用内独立悬浮窗口，适合计算器、临时笔记、小工具。安装后自动打开，支持拖动、缩放、关闭与从插件库重新打开；默认宽约420px，height为初始内容高度，使用响应式布局。"),
                "bundle", "apiVersion=1,id(小写字母数字横线),title,description,icon,slot,height,html,css,javascript；原有底部插槽height=60–360，新标签页/悬浮窗口height=60–720；同 id 安装覆盖并启用",
                "icon", "必须由你绘制独立的静态 SVG 图标，建议 viewBox='0 0 64 64'，xmlns='http://www.w3.org/2000/svg'。"
                + "列表显示约40px，图形简洁、留白均匀、色彩在浅色和深色背景上都清楚。使用明确颜色而非 CSS 变量或 currentColor。"
                + "支持 svg/g/path/rect/circle/ellipse/line/polyline/polygon/defs/linearGradient/radialGradient/stop/clipPath/title/desc，"
                + "通过属性设置 fill/stroke/opacity/transform，渐变和裁剪仅支持 url(#内部ID)。禁止 style/class/text/image/use/foreignObject/script、事件、外链、动画。"
                + "最大16000字符，最多256个元素、嵌套16层；在插件修改时保留或按要求重绘，不能返回图标名称。",
                "sdk", "HTML 是正文片段；CSS 是普通 CSS；javascript 是 async 函数体，直接操作 document，可 await。禁止 import/require、外部依赖、网络。"
                + "gode.state 是启动时持久状态快照；await gode.setState(JSON可序列化值) 保存自身状态（最多32768字符）；gode.onDispose(fn) 注册卸载回调。"
                + "document.documentElement.dataset.theme 为 light/dark；可监听 window 的 gode:theme 事件。CSS 变量 --bg、--text、--muted、--accent、--border 与宿主同步。"
                + "setInterval/事件监听需在 onDispose 清理；定时器应保存截止时间而非每秒写盘。插件在独立 iframe 内，无法访问宿主 DOM、Node 或登录数据。"
                + "返回后 list 可检查 runtime.status 与 error；active 表示脚本启动成功，不代表功能已通过人工验证。",
                "example", Map.of("apiVersion", 1, "id", "counter", "title", "计数器", "description", "点击累计次数", "icon",
                        "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 64 64'><rect x='6' y='6' width='52' height='52' rx='14' fill='#2563eb'/><circle cx='32' cy='32' r='17' fill='#fff'/><path d='M32 23v18M23 32h18' stroke='#2563eb' stroke-width='5' stroke-linecap='round'/></svg>",
                        "slot", "chat.composer", "height", 80, "html", "<button id='add'>累计 <span id='n'></span></button>",
                        "css", "button{padding:8px 12px}", "javascript",
                        "let n=Number(gode.state?.n)||0; const out=document.querySelector('#n');out.textContent=n;document.querySelector('#add').onclick=async()=>{out.textContent=++n;await gode.setState({n})};"));
    }
}
