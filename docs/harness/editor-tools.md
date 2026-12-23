# 编辑器工具与 Diff 确认

参考 DSH 的“工具定义 → 执行适配器 → 用户交互 → 工具结果 → Loop 继续”方式，
将当前 Monaco 编辑器作为受限工作区。工具不直接读写任意磁盘文件，不运行或提交力扣。

## 使用

重启 IDEA 的 `com.gode.Application`，重启桌面 `npm run dev`。无需打包或新增环境变量。
在聊天中发送：

```text
读取当前编辑器代码，检查边界条件，提出修改建议，用 Diff 展示，等我确认后再应用。
```

模型调用工具后，中间编辑区显示原代码与建议代码，删除为红色、新增为绿色。
宽度足够时并排展示，窄窗口自动使用行内对比；顶部可以切换对比方式。
三栏宽度保持原有设置。可选择：

- **接受修改**：校验版本，本地保存后应用修改；一次 Ctrl+Z 可撤销此次代码变更。
- **拒绝**：保持原代码，工具返回拒绝结果，模型继续回答。
- **查看原代码**：暂时返回可编辑的原代码；建议继续等待，可通过“查看修改”返回。
- **停止回复**：取消待确认建议，等待桌面确认结算，不自动应用。

只有实际接受并应用成功，模型才会收到 `status=applied`。Diff 确认就是此次本地修改的审批，
不再出现第二份通用审批卡。运行与正式提交仍由原有按钮触发。

## 两个工具

```json
{"name":"read_editor","arguments":{}}
```

读取 Monaco 的实时模型，而非可能滞后的聊天附件或 React 文本快照。返回：

```json
{
  "status": "read",
  "documentId": "1.java",
  "baseVersion": "由编辑器生成的不透明版本",
  "problemSlug": "two-sum",
  "title": "两数之和",
  "language": "java",
  "content": "class Solution { ... }",
  "editable": true
}
```

“附带代码”只控制普通消息是否附带代码；用户要求分析或修改代码时，模型也可以主动调用此工具。
单次代码上限 200000 个 UTF-16 代码单元；大工具结果沿用现有附件及 `read_tool_result` 机制。

```json
{
  "name": "propose_editor_edit",
  "arguments": {
    "documentId": "1.java",
    "baseVersion": "本轮 read_editor 返回的实际版本",
    "content": "class Solution { /* 建议修改后的完整代码 */ }",
    "summary": "修复数组越界条件"
  }
}
```

必须在同一次聊天请求中先读取目标版本。Electron 缓存真实读取的原文，
模型不能自行提供或伪造 Diff 的原始内容。建议为完整代码，不接受路径、force 覆盖参数。

## 冲突与可靠性

版本包含 Monaco 模型身份、递增版本、文档切换/重置代数和文档标识。
展示建议前、点击接受时均校验文档、版本、原始文本。输入后又撤销、切换语言/题目或重置代码，
都会使旧版本失效。冲突返回 `EDITOR_VERSION_CONFLICT`，未覆盖新内容；需要重新读取后提出新建议。

本地存储校验失败返回 `EDITOR_STORAGE_FAILED`，不应用代码。
应用使用 Monaco 的编辑事务与 undo stop，不以 setValue 清空用户撤销记录。

Java 和 Electron 都将任务绑定到实际请求、会话及一次性 taskId；IPC 回复仅接受主工作台主 frame。
任意旧任务、其他会话和嵌入插件 frame 无权确认当前修改。每轮结束清除读取凭证，
旧会话恢复后必须重新读取。修改确认最长等待 10 分钟，读取等待约 15 秒。
取消时等待桌面回传结果；如果应用可能已发生但确认丢失，返回 `TOOL_OUTCOME_UNKNOWN`，要求读取核对，
不会自动重复修改。

## 保存与恢复

- 实际代码沿用 `gode.workbench.codes` 本地存储，与手工编辑相同，最终由 Electron 用户数据目录持久保存。
- 工具读取的快照、修改建议、应用/拒绝/冲突结果沿用当前会话的 JSONL 工具事件。
- 重启或重放历史不会再次应用旧建议，也不会恢复失效的待确认 Diff。
- 当前不提供单个修改块接受、三方合并、磁盘工程文件读写；一次接受整份建议。

## 目录与调用链

```text
domain/workbench/editor/adapter/port/
  IEditorPort / EditorOperationException
domain/agent/service/runtime/editor/
  EditorTool                          # 两个工具的定义、校验及结果转换
domain/agent/service/runtime/plugin/builtin/
  EditorToolsPlugin                   # 注册与卸载
infrastructure/adapter/workbench/editor/
  DesktopEditorBridge                 # 任务身份、派发、取消和结果结算
app/desktop/
  DesktopBackendConfiguration         # Spring 装配
  DesktopChatServer                    # 当前轮次绑定及结果 HTTP 入口
```

```text
模型 → EditorTool → IEditorPort → DesktopEditorBridge
    → NDJSON editor-tool → Electron loop-chat.cjs
    → editor-bridge.cjs → preload → useEditorTools
    → CodeEditor / EditorDiffReview → 用户接受或拒绝
    → editor:reply → HTTP editor-tool-result → Java 工具结果 → Loop
```

前端文件位于 `src/lib/editor`、`src/components/editor`；
`App.tsx` 负责连接现有题目/语言、本地代码状态及 Monaco 编辑器句柄。
