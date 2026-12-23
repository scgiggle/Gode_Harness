# 题目与编辑器上下文去重

桌面每次发送当前题目和可选代码的结构化快照，Java 按会话决定是否需要向模型追加。前端不维护“已发送版本”，因此刷新和恢复会话不影响判断。

## 请求与边界

`send`、运行中 `steer` 使用相同字段：

```json
{
  "text": "为什么需要 Math.max？",
  "problemContext": {
    "problem": {"slug": "two-sum", "text": "完整题目、示例和约束"},
    "includeCode": true,
    "code": {"language": "java", "text": "class Solution { ... }"}
  }
}
```

未附带代码必须使用 `includeCode: false, code: null`。未选择题目使用 `problem: null, includeCode: false, code: null`。未附带代码不会删除历史代码，但会明确提醒模型不能把历史代码当作当前编辑器快照。

Electron 与 Java 均校验对象、类型、选择一致性和大小，总内容上限仍为180000个 UTF-16 单元。代码语言和完整原文参与 SHA-256，保留空格、换行；哈希由 Java 计算，不接受客户端指定版本。

## 日志与模型消息

- `ProblemContextSaved` 保存不可变内容和哈希，同一会话中相同内容只保存一次。
- `ProblemContextSelected` 将本次选择绑定用户消息 ID，引用题目、代码哈希；空引用具有明确含义。
- 真正的问题、快照、选择和必要的资料消息在同一日志批次中提交。写盘失败不会发布部分内存状态。
- 完整资料使用 `MessageSource.Context("problem-context:problem:<hash>")` / `code:<hash>` 独立进入可见历史，用户输入仍是普通 User 来源，Skill 的 `/name` 只扫描真实问题。
- 非消息事件不发给模型。相同版本仍完整可见时，只追加新问题；修改代码只补充代码；切题、切回旧题重新声明当前题目及本次代码选择。
- 聊天视图只展示问题和“附带上下文”状态，不把内部资料渲染成额外用户气泡。

`InboxContextQueued` 持久化运行中补充消息及其快照，领取时才原子生成 Saved/Selected 和模型资料。取消未领取消息不会改变当前选择。旧 `InboxQueued` 仍可恢复。

## 压缩与恢复

每次模型请求前、自动压缩后、超限恢复重试前，检查当前可见的资料消息。摘要不等同于完整快照；资料被隐藏时从日志恢复完整版本。最新实际用户输入（包括 Fork 子任务输入）不会被选为待摘要区域，仅有代码尾块保留不算保留了问题。

恢复内容参与完整输入估算。启用压缩预算时，如果恢复后仍超过窗口减输出预留和余量，返回明确错误，不循环摘要和重新注入；服务端超限重试仍至多一次。

新会话分别计算，重启后从 JSONL 恢复。Fork 复制到的快照属于其历史，Spawn 不会获得父快照。保留原日志，不迁移或批量删除旧日志中的重复文本。旧客户端 `context` 字符串继续按原方式处理；不能与结构化快照同时提交。替换 Loop 如未实现结构化输入重载，框架降级为完整上下文普通消息，不静默丢失题目和代码。

## Grafana 验收

在 `context.prepare` 查看：

- `gode.context.problem.action`: `appended`、`reused`、`restored`。
- `gode.context.problem.reason`: `initial`、`unchanged`、`problem_changed`、`code_changed`、`not_visible`、`not_managed`。

只记录决策，不把题目、代码、哈希加入指标标签。调用前、压缩后各有一次检查，因此一轮可能有多个检查 Span，不能据此认为发了多次模型请求。

同一道题、同一份代码追问三轮，在第三轮 `model.request` 关联的 `gode.model.record.file` 中，应只有一份该题目和一份该版本代码。Token 仍会因新增问题、回答、Skill 等增长；缓存命中也不保证每次相同。

## 代码位置

- `gode-workbench/src/lib/chat/problemContext.ts`：桌面请求类型。
- `gode-workbench/electron/problem-context.cjs`：IPC 数据校验。
- `gode-server-app/.../desktop/ProblemContextRequest.java`：HTTP 请求校验与转换。
- `gode-server-domain/.../model/valobj/context/ProblemContextInput.java`：资料快照与内容哈希。
- `gode-server-domain/.../model/valobj/runtime/AgentInput.java`：问题与资料分离的执行输入。
- `gode-server-domain/.../service/runtime/context/problem/ProblemContextJournal.java`：原子提交计划、可见性判断和恢复。
- `ReactLoopAgent`、`SessionInbox`：接收、领取与请求前检查。

覆盖测试包括多轮复用、版本更新、切回旧题、代码取消附带、会话隔离、持久化重启、信箱领取/丢弃、写盘失败、取消、自动压缩恢复、Fork 选区、预算拒绝、作用域透传、HTTP 链路和 OTel 属性。
