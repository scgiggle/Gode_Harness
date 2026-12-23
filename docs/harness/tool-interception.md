# 工具执行拦截

参考本地 DSH 的 `packages/core/tools/src/events.ts`、`contracts.ts`、`pipeline.ts`，将执行前策略、执行后策略、最终结果观察分开。插件注册策略，通用运行层执行策略；力扣业务规则留在学习模块。

## 调用链

```text
ReactLoopAgent 记录工具调用，通知界面
  → DefaultToolRuntime 查找工具、检查可用性、解析并校验参数
  → ToolExecutionPipeline
      → before：按注册顺序执行；拒绝/取消终止，审批等待决定，允许后继续剩余策略
      → 再检查取消状态、原工具是否仍注册及可用
      → ToolTimeoutPolicy 派生取消信号，执行工具（只派发一次，等待结算）
      → after：按注册顺序处理结果，下一项收到上一项变换后的结果
      → retain：全部后置决策完成后，对最终正文做可恢复的大小管理
  → 最终监听通知
  → Loop 保存最终结果，更新执行记录，再交给模型
```

未知工具、无权使用的工具、非法 JSON 和参数校验失败在进入策略流水线前返回错误。普通工具异常按“结果未知”交给后置策略，不自动重试；Loop 保留原有的保守行为，停止派发本批后续工具。

监听器只能观察最终返回的结果，普通监听异常不改变执行结果。拦截器的普通异常则会产生明确的执行错误，前置异常不启动工具；后置异常明确提示操作可能已经生效。严重的 Java `Error` 保留传播。

## 目录

```text
gode-server-domain/src/main/java/com/gode/domain/agent/
├─ model/valobj/tool/intercept/
│  ├─ ToolInvocation.java          # 调用身份、可信上下文、参数副本、原始取消信号
│  ├─ PreToolDecision.java         # Allow / Deny / Cancel / Ask
│  └─ PostToolDecision.java        # Accept / Block，正文替换和附加上下文
└─ service/runtime/tool/intercept/
   ├─ ToolExecutionInterceptor.java # before / after 接口
   ├─ ToolInterceptorRegistry.java  # 按顺序注册、撤销、每次调用取快照
   └─ ToolExecutionPipeline.java    # 决策、执行、结果处理和取消结算

gode-server-infrastructure/.../adapter/learning/tool/
├─ LearningToolPolicy.java         # 笔记登录检查、可选 Agent 学习工具只读策略
└─ LearningToolsPlugin.java        # 注册学习工具及其策略
```

`PluginContext.interceptTools(...)` 把撤销动作交给已有清理作用域；插件停止或启动失败时自动撤销。新调用不再取到已撤销策略，已经取得快照的调用仍用同一份策略完成结算，不强行丢弃其异步任务。运行层、插件管理器共享 Spring 装配的同一个 `ToolInterceptorRegistry`。

## 插件接入示例

在插件的 `apply` 中注册：

```java
context.interceptTools(new ToolExecutionInterceptor() {
    @Override
    public CompletionStage<PreToolDecision> before(ToolInvocation invocation) {
        if (invocation.name().equals("some_write_tool")) {
            return CompletableFuture.completedFuture(
                    PreToolDecision.deny("当前操作不允许执行"));
        }
        return CompletableFuture.completedFuture(PreToolDecision.allow());
    }

    @Override
    public CompletionStage<PostToolDecision> after(
            ToolInvocation invocation, ToolExecutionResult result) {
        // 可以按工具名和返回结果选择正文变换，默认保留。
        return CompletableFuture.completedFuture(PostToolDecision.accept());
    }
});
```

后置接口可以返回：

```java
PostToolDecision.accept();                        // 原样保留
PostToolDecision.replaceContent(filteredBlocks);  // 替换模型、日志和页面收到的正文
PostToolDecision.enrich(extraUserMessages);       // 附加上下文，由 Loop 在整组工具结果后添加
PostToolDecision.block("这份结果不允许继续使用");     // 错误结果，终止后置链
```

`Accept` 保留原始错误标记、错误码和结束本轮标记；失败不能伪装成成功。`Block` 不撤销已完成的操作，丢弃原结果的附加上下文，仅保留阻断决策明确提供的上下文。已有错误身份（尤其是结果未知）不会被阻断覆盖。错误码前缀保留在现有结果正文中，供历史执行视图恢复；不改变会话日志格式。

`invocation.arguments()` 每次返回独立副本，避免策略改变已经记录的参数或影响其他策略。异步策略应使用 `invocation.cancellation()` 响应取消，在自有工作结算后完成其 `CompletionStage`；流水线等待结算并再次检查取消，不把未完成写入当作已经停止。

## 已启用的学习策略及验证方式

默认开启笔记登录检查：未绑定已登录力扣账号时，`leetcode_notes` 的读取和保存会在工具执行前被拒绝；`describe` 不受影响。本地错题本继续支持未登录的 `local` 空间。

可在 IDEA 的 `com.gode.Application` 环境变量中增加：

```text
GODE_AGENT_LEARNING_READ_ONLY=true
```

重新启动后，Agent 仍能查询笔记和错题，但保存笔记、保存复盘、开始复习、标记掌握、删除错题会被拒绝。聊天执行记录显示“已拦截”，展开能看到原因；重新打开历史也保留此状态。此开关只作用于 Agent 学习工具，页面手动编辑仍沿用原接口。

默认值为 `false`；读写能力另受默认开启的交互式写审批约束。测试后删除此变量或改回 `false`，再重启后端。

## 与 DSH 的对应及当前范围

- 对应 `tools/pre-execute`、`tools/post-execute`、`tools/result` 的职责划分。
- Java 使用按顺序返回显式决策的链，未照搬 Cordis 的 `next()` waterfall 语法。
- `Ask` 已接通聊天审批卡；允许后继续剩余前置策略，拒绝或取消不执行工具。只有没有可用审批端口时才返回 `TOOL_APPROVAL_UNAVAILABLE`，见 [持久任务清单与交互式审批](tasks-and-approval.md)。
- 未增加 `tools/execute` around 包装 API、自动重试和 Agent 作用域。合作式超时见 [工具超时与写入可靠性](tool-timeout-reliability.md)；并行调度已按 `prepare / dispatch / complete` 接入，只有执行体重叠，前后策略、最终监听通知和日志结果保持模型顺序，见 [工具并行调度](tool-parallel-scheduling.md)。
- 结果大小管理已通过独立插件接入 `retain`，见 [工具结果大小管理](tool-result-size.md)。完整最终正文保存为本地附件，模型和日志接收有恢复提示的预览；不默认改写力扣云端笔记。

验证包含 Java reactor 编译、前端 TypeScript 检查、37 项隔离执行与生命周期断言、40 项现有桌面回归测试。隔离桌面使用真实 Java Loop、H2、Electron 以及模拟模型/力扣接口，验证只读拒绝不落库、不发笔记写请求，拒绝结果进入模型请求和历史界面；默认模式的笔记读写、错题复盘及重启恢复也通过。未测试性修改真实账号的云端笔记，未打包安装程序。
