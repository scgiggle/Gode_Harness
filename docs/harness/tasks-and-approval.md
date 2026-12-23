# 持久任务清单与交互式审批

参考 DSH 的 `packages/todo/tool-todo`、`packages/interaction/user-approval` 和工具执行流水线，接入现有 Java Loop、插件生命周期和桌面聊天协议。业务能力没有塞进 Loop，也没有增加一套独立数据库。

## 使用

在 IDEA 重新编译并启动 `com.gode.Application`，再关闭并重新运行桌面 `npm run dev`。本次修改包含 Electron 主进程，单独刷新页面不足以更新。无需打包。

可以发送：

> 先列任务清单，分析当前题目的解法，再整理复盘保存到我的力扣笔记。实际完成一步后更新清单。

复杂任务由模型调用 `todo_write` 创建清单，聊天顶部显示可折叠的进度。笔记写入前，工具卡片下方出现审批卡，展开可查看完整参数，选择「拒绝」或「允许本次」。需要先登录力扣；未登录时会先由已有登录策略拒绝，不弹无意义的审批。

清单由模型更新，不是自动执行器，也不代表写入一定成功。所有条目均为 `completed` 时，顶部清单自动隐藏，日志和清单状态仍保留；出现新的未完成项时再次显示。打开历史会话时同样遵循这一规则。简单问答不强制列计划。可以要求「把当前任务清单清空」。

## 清单的持久化

`todo_write` 每次替换完整列表，参数格式：

```json
{
  "todos": [
    {"content": "分析当前题目", "status": "completed"},
    {"content": "整理复盘", "status": "in_progress"},
    {"content": "保存力扣笔记", "status": "pending"}
  ]
}
```

最多 30 项，每项正文去除首尾空白后为 1..300 字符，正文不能重复；允许多项同时进行。`{"todos":[]}` 清空。更新工具默认独占执行，避免并发替换互相覆盖。

每次更新先向当前会话日志追加 `todo/write`，写盘后推送 `todos` 桌面事件。重新打开会话时，从最后一条 `todo/write` 恢复清单。新会话互相隔离，切换题目仍保留同一个会话的清单。

下一轮将最新清单作为 `<task-list>` 背景附在用户消息里并持久化，明确标注不代表用户要求自动继续；清单事件本身不属于模型可见的消息 surface。这样旧工具结果被裁剪或摘要后，下一轮仍能拿到当前清单。

这里对 DSH 做了有意适配：本地参考版本的清单投影会在下一轮开始时清理，本项目按「持久任务清单」需求跨轮保留，直到模型替换或清空，不照搬其清理时机。

## 审批范围与配置

默认开启，无需额外配置：

```dotenv
GODE_AGENT_WRITE_APPROVAL=true
```

此变量由 Java 读取，修改后重启 IDEA 后端。设为 `false` 可关闭内置写审批策略，任务清单工具继续可用。

| Agent 工具 | 需要审批的 action |
| --- | --- |
| `leetcode_notes` | `save` |
| `mistake_book` | `save`、`mark_unmastered`、`mark_mastered`、`delete`（兼容旧会话的 `start_review`） |
| `workbench_plugin` | `install`、`enable`、`disable`、`remove` |
| `write_skill` | `save`，创建或修改 Skill 主文件及参考文件 |

读取、说明、清单更新不审批。已有 `GODE_AGENT_LEARNING_READ_ONLY=true` 仍优先拒绝学习工具写入，批准无法绕过。页面手动保存笔记、操作错题或管理插件继续使用原接口，此策略只覆盖 Agent 工具链。未来新增写工具需要显式纳入策略。

调用过程：

```text
模型返回工具调用
  → 参数校验及既有登录/只读策略
  → WriteApprovalPolicy 返回 Ask
  → 日志记录 approval/requested → 桌面显示参数与审批按钮
  → 用户选择 → 日志记录 approval/resolved
      ├─ 允许：继续剩余前置策略，再检查取消、原工具身份及可用性
      │         → 只派发本次原参数 → 后置处理 → 结果进入日志与模型
      ├─ 拒绝：返回 TOOL_EXECUTION_DENIED，不启动工具
      └─ 取消：返回 TOOL_ABORTED_BEFORE_DISPATCH，不启动工具
```

审批不修改参数、不授予某类工具的永久权限、不自动重试写入。相同工具下一次调用仍需重新确认。已有工具执行超时从执行体开始计时，不把用户阅读审批的时间计作工具运行时间。

审批请求和决定先写盘再展示或放行。记录失败不放行。没有接通审批端口时返回 `TOOL_APPROVAL_UNAVAILABLE`。桌面仅能回答当前请求、当前会话的待处理审批，重复回答、旧请求和跨会话回答均拒绝；回答使用本轮固定的后端连接。

点击停止、桌面断开或后端正常关闭会取消等待。异常退出后，恢复会话会将未解决审批补记为 `CANCELLED`，历史按钮失效；不重新授予权限，也不重放历史工具。批准记录说明用户曾许可，不证明业务完成，最终是否成功仍以工具结果为准。

## DDD 文件关系

以下领域路径位于 `gode-server-domain/src/main/java/com/gode/domain/agent/`：

```text
model/valobj/task/TodoItem.java                 # 清单条目与整表约束
model/valobj/approval/                         # 不可变请求与审批结果
model/valobj/session/SessionEventData.java       # 清单、审批审计事件
adapter/port/IToolApprovalPort.java             # 运行层依赖的异步审批端口
service/runtime/session/SessionRuntimeRegistry.java # 可信的活跃会话绑定
service/runtime/task/SessionTaskService.java    # 清单写入与恢复投影
service/runtime/tool/builtin/TodoWriteTool.java # 模型工具适配
service/runtime/approval/ToolApprovalService.java # 等待、决策、取消、历史
service/runtime/approval/WriteApprovalPolicy.java # 需要审批的写操作范围
service/runtime/plugin/builtin/TaskAndApprovalPlugin.java # 注册工具和策略
service/runtime/tool/intercept/ToolExecutionPipeline.java # Ask → 等待 → 继续/拒绝
service/runtime/session/InterruptedSessionRecovery.java # 重启取消未决审批
```

`gode-server-app/.../desktop/DesktopBackendConfiguration` 装配共享服务，`DesktopChatServer` 绑定活跃轮次、提供 `/api/chat/approval` 并推送事件。基础设施沿用已有 JSONL 编解码和存储，无业务倒置依赖。

桌面链路：`electron/loop-chat.cjs` 校验请求归属并转发 → `src/lib/useLoopChat.ts` 维护当前会话投影 → `TaskChecklist.tsx` / `ApprovalCard.tsx` 显示；`ChatPanel.tsx` 将审批放在对应工具记录下方。

## 保存与验证

数据仍位于 `D:/Gode Harness/sessions/<sessionId>/session.jsonl`（或配置的 session root），没有额外任务文件。清单和审批记录与聊天一起删除。新增事件沿用日志 v1 编码；旧版程序不认识新事件，不应降级打开含这些事件的日志。

已验证 Java 编译、TypeScript 检查、39 项任务/审批隔离断言，以及既有拦截、超时、结果大小、并行调度回归。真实 Java + Electron 隔离实测覆盖清单更新和历史恢复、审批前零写入、允许一次、拒绝、停止、跨会话旧答复、后端退出恢复，以及浅深主题。测试使用模拟模型和力扣接口，没有写入真实云端笔记或打包安装程序。
