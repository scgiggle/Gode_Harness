# 工具超时与写入可靠性

参考 DSH 的 `packages/guard/timeout-policy/src/index.ts` 与 `packages/core/tools/src/contracts.ts`：工具声明合作式预算，运行层派生取消信号；期限到达只发起取消，等待工具结算后分类，不用 `race` 提前宣布工作停止，也不自动重试写操作。

[工具并行调度](tool-parallel-scheduling.md) 使用每次调用独立的预算和取消信号；取消整批时停止补充并等待所有已启动调用，保存仍作为独占屏障执行。

## 调用链与目录

```text
ToolExecutionPipeline.before
  → 再检查原始取消信号及工具是否仍可用
  → ToolTimeoutPolicy（执行一次，绑定调用方取消与工具预算）
      → RuntimeTool.execute（收到派生 CancellationToken）
      → 等待结果结算，保留 TOOL_OUTCOME_UNKNOWN 优先级
  → ToolExecutionPipeline.after（看到规范化后的结果、原始取消信号）
  → 监听器、会话日志、执行卡片
```

领域层文件：

- `domain/agent/service/runtime/tool/RuntimeTool.java`：`timeoutMs(arguments)`，默认 0，不限时。预算不进入 `ToolSchema`，模型看不到。
- `domain/agent/service/runtime/tool/intercept/ToolTimeoutPolicy.java`：期限、原取消传递、等待结算、定时器和注册清理。不改变插件的启停注册方式；当前是通用运行层策略，没有增加 Cordis around 包装 API。
- `domain/learning/notes/adapter/port/NotesOperationException.java`：跨桌面边界保留超时、取消、普通失败、结果未知分类。

基础设施和桌面文件：

- `infrastructure/adapter/learning/desktop/DesktopLearningBridge.java`：请求关联、`desktop-tool-cancel`、取消确认宽限期、迟到结果校验。
- `infrastructure/adapter/learning/tool/LeetcodeNotesTool.java`：声明预算，保留结果未知错误码，交给现有 Loop 停止本批后续派发。
- `electron/loop-chat.cjs`、`electron/learning/learning-client.cjs`、`electron/leetcode-account.cjs`：逐任务传递 AbortSignal，取消后仍回传结算；不阻塞 NDJSON 读取等待任务结果。
- `electron/leetcode-notes.cjs`：把信号传给真实请求；写前登记、写后确认、回执重读核对。
- `electron/learning/note-write-journal.cjs`：原子替换持久化记录；读取或写入记录失败时不继续发送 mutation。
- `src/components/ProblemNotes.tsx`、`src/lib/useLeetcodeNotes.ts`：保留待核对草稿、显示保护状态，人工确认后解除未知写入保护。
- `src/components/learning/MistakeBookPanel.tsx`：保存前持久化草稿和 sourceId；响应丢失后重开重试复用相同编号。

## 默认期限

| 环节 | 默认值 | 到期行为 |
| --- | --- | --- |
| Agent 笔记 list/save 工具 | 60 秒 | 请求取消，等待执行结果结算 |
| 桌面笔记完整操作 | 60 秒 | 取消在途请求，后续分页不再发出 |
| 单次力扣笔记 HTTP | 20 秒 | 终止本次网络等待 |
| Java 桌面桥接通信看门狗 | 75 秒 | 向桌面发送取消 |
| 取消结果确认宽限期 | 10 秒 | 写入无法确认则返回结果未知 |

`describe` 不设置预算。其他工具默认不设置预算；特别是当前同步 JDBC 工具，未声称可以强制取消。新增工具只有在实现方确实转发信号并能结束自有工作时，才应覆盖 `timeoutMs`。合作式超时不能强杀不响应取消的同进程代码。

单次 HTTP 超时可能先于 60 秒预算到期：只读查询标记 `TOOL_TIMEOUT`；已发出 mutation 的请求则优先标记 `TOOL_OUTCOME_UNKNOWN`。执行卡片分别显示“已超时”和“结果待核实”，日志正文保留错误码，历史页面也能恢复。

## 保存结果不确定时

1. 发出笔记 mutation 前，先原子保存待确认记录。只记录哈希、时间和确认后的笔记 ID，不保存 Cookie 或笔记正文。
2. 收到完整且通过校验的保存响应后，保存确认回执。
3. 请求发出后断网、超时、取消、账号变化、返回内容不匹配，都不能推断“没有保存”。保留待确认记录，阻止同账号、同题、同目标再次写入；新建目标也不能靠更换正文绕过。
4. 此记录跨桌面重启、登出保留。用户在笔记页刷新核对云端原文，点击“已核对，继续编辑”才解除未知记录。Agent 的工具协议没有该解除操作。
5. 已确认保存但回传给 Java/页面的响应丢失时，相同请求重试先按回执 ID 重新查询笔记。正文一致就返回已保存结果，不再发 mutation；原文已变化则返回冲突。更新回执还匹配原 baseVersion，允许取得新版本后主动改回以前的内容。

默认记录文件为 `D:/Gode Harness/learning/note-writes.json`。设置 `GODE_DATA_DIR` 或 Electron `--user-data-dir` 后，跟随桌面数据目录。错题草稿与 sourceId 沿用 Electron Session 的 localStorage，按账号和题目区分；H2 原有事务及 sourceId 唯一约束继续负责数据库幂等。

Java 与 Electron 之间失联时，宽限期结束只能说明没有收到确认，不能证明力扣或桌面工作已经停止。迟到结果不重放、不再次发起写入。本地保护加上回执核对可以减少重复写，但力扣没有官方幂等键、原子版本条件更新和回滚接口，不能承诺跨网络 exactly-once。

## 使用与验证

无需新增环境变量。在 IDEA 重新编译并运行 `com.gode.Application`，完全退出桌面应用后重新运行开发启动命令；不需要打包。

验证使用临时数据和模拟力扣接口，没有写真实账号：Java 编译、TypeScript 检查、原有 37 项拦截断言、新增 20 项超时/桥接结算断言、49 项 Node 回归；真实 Java Loop + Electron + 临时 H2 验证笔记未知保护与人工核对、错题提交后丢响应、重开后幂等重试，以及原有读写、账号隔离、重启恢复和删除。
