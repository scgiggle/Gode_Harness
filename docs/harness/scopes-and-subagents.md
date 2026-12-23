# Agent 作用域、子任务与配置装配

这部分参考 TypeScript 原版 DSH 的分层注册、进程内 Spawn / Fork、受管理 activation 和配置组合思想，沿用 Gode 的 Java 17、DDD 和同步 `runTurn`。没有移植 Cordis，也没有照搬 Java 改写版的目录。

## 如何使用

仍在 IDEA 中运行 `com.gode.Application`，桌面开发启动方式不变。默认启用子 Agent，不需要新填模型配置；每个子任务使用父 Agent 创建时绑定的模型运行时和模型参数，拥有独立的消息、Loop、压缩策略实例和日志。

可以在聊天中输入：

> 先读取当前代码，然后分别派发 correctness 和 complexity 子 Agent，独立检查正确性和复杂度。把完整题目、代码和检查目标交给它们，最后汇总结果。不要修改代码。

父 Agent 通过原有 `read_editor` 取得代码后，在委派任务里提供资料。默认子 Agent 没有编辑器写入、笔记写入、插件安装等工具。Spawn 不复制父聊天历史；Fork 复制已结束轮次。桌面原有可展开工具卡片会显示“派发子 Agent”“派发 Fork 子 Agent”“等待子任务”等操作；最终回答由父 Agent 汇总。

模型可调用 `subagent`：

```json
{"action":"spawn","profile":"correctness","task":"完整题目、完整代码和明确检查目标"}
```

`spawn` 返回任务 ID 和状态，不等待最终答案。后续操作：

```json
{"action":"list"}
{"action":"wait","taskId":"spawn 返回的 UUID"}
{"action":"send","taskId":"spawn 返回的 UUID","task":"补充资料或后续问题"}
{"action":"cancel","taskId":"spawn 返回的 UUID"}
```

`send` 对运行中的子 Agent 使用信箱追加，对结束的子 Agent 在原子会话开启新轮次。子任务在最后收尾的极短窗口可能拒绝追加，调用方应在读取到终结状态后再明确继续。

## Fork：继承此前讨论

先进行一轮正常对话，例如让主 Agent 读取并讨论当前题目和代码。等回答结束后，再发送：

> 请用 fork_agent 创建 correctness 子 Agent，沿用此前讨论检查这份代码的边界条件，最后由你汇总。不要修改代码。

模型可调用 `fork_agent`：

```json
{"profile":"correctness","task":"基于此前题目和代码，检查边界条件并给出反例，不修改代码。"}
```

返回值包含 `taskId`、`sessionId`、`mode: "FORK"`、`seedLength` 和任务状态。`seedLength` 是继承的事件数量，不是消息数量。后续使用同一个 `subagent` 工具的 `wait/list/send/cancel`，将上例中的任务 ID 换成 Fork 返回的 ID。

| 行为 | Spawn | Fork |
| --- | --- | --- |
| 创建入口 | `subagent` 的 `spawn` | `fork_agent` |
| 初始历史 | 空历史，另加角色说明 | 父会话从 seq 0 到最后一个 `TurnEnd` 的完整事件前缀 |
| 当前轮的题目、代码和工具结果 | 需要写进 task | 同样需要写进 task；当前轮完全不在快照里 |
| 后续父会话更新 | 不接收 | 不接收 |
| 继续方式 | `subagent/send` | `subagent/send`，继续已保存的快照，不重新复制父会话 |
| 权限与限制 | 角色工具名单、父级限制、并发、深度、超时 | 相同；历史中的授权不成为新权限 |

这与 DSH `subagent-fork-in-process` 的 `completedTurnPrefix` 边界一致：最后一轮可以是正常结束、取消或中断，但必须已有 `TurnEnd`；首次对话没有已结束轮次时，Fork 的初始历史为空。当前轮可能有未配对的工具调用，因此不复制。

历史前缀在创建时原样写进子日志，保留事件序号、时间、工具结果及压缩的 `Append/Replace` 关系。模型读取的是重放后的可见消息，已被摘要替换的原文不会重新进入上下文。非空种子前面不插入额外系统消息，子角色和任务说明放在种子之后的新任务消息里。

父会话原有的子任务记录和待领取信箱只作为继承资料，不会变成新子 Agent 的任务或输入。返回父方的结果只取子 Agent 本次执行中新写入的回答；提前失败或取消时不会把继承的父回答或上次子回答当作新结果。

```text
父会话：第 1 轮（题目、代码、讨论、TurnEnd）→ 第 2 轮（调用 fork_agent）
子会话：复制第 1 轮 → 写入 Fork 关系 → 执行新任务 → 独立保存 → 返回父 Agent
父会话继续第 3 轮后，子会话仍保留创建时的快照。
```

Gode 保留已有宿主配置的角色和工具名单；这部分并非逐项复刻 DSH 的 preset 组合、模型路由或结构化结果协议。默认最大委派深度仍是 1，子 Agent 不会因为获得 `fork_agent` 工具就绕过深度限制。自定义角色若允许深度 2 的嵌套 Fork，需要在工具名单中同时允许 `fork_agent` 和用于后续控制的 `subagent`。

## 一次执行如何流转

Spawn、Fork 和结束后继续还支持可选的 `outputSchema`，通过局部结果工具提交经过校验的结构化值，见 [子 Agent 结构化结果](subagent-structured-output.md)。

```text
DesktopChatServer.bindSession
  → ScopedAgentFactory.create
      → 从全局能力创建独立 AgentCapabilityScope
      → 创建绑定身份的工具运行时
      → AgentRegistry.create → Loop 插件提供执行器
      → SubagentService.bind 绑定轮次生命周期和完成通知

父 Loop 调用 subagent/spawn
  → 校验可信父会话、角色、深度、并发与任务数量
  → 子作用域继承能力，再按角色工具名单收窄
  → 持久化子系统提示词、父子关系及运行状态
  → 专用工作线程运行独立 Loop，立即向父方返回 taskId

子 Loop 完成
  → 保存子日志及父日志中的终结状态
  → 父 Loop 在完整工具组之后领取通知
  → 通知先写日志，再进入下一次模型请求
  → 父模型汇总回答
```

父模型提前返回普通文本时，正常结束钩子会等待仍在运行的子任务，提交通知后继续一个步骤。仍受父 Loop 的 `maxSteps` 限制。用户点击停止、父轮次出错或达到步骤上限时会取消剩余子任务，并等待它们结算。不会在父对话停止后悄悄继续。

默认每个父 Agent 同时最多 3 个子任务、每个 Agent 句柄最多 32 个任务、委派深度 1、单次子轮次超时 180 秒。全服务最多 16 个活跃子轮次，超出时明确拒绝，不无限排队。深度可配置为 1 或 2，单父并发可配置为 1～4。子任务步骤上限取角色与父配置的较小值。

## 作用域规则

- 全局注册对全部后代可见；某个 Agent 的注册对自己和后代可见，对父级和兄弟不可见。
- 同名工具或同名提示词段采用最近作用域的定义。同一层重名拒绝。
- 匿名上下文扩展叠加执行，监听器与执行策略沿祖先链累积；局部允许不能跳过祖先拒绝策略。
- 工具名单沿继承链取限制交集，子级不能通过再次注册、猜工具名称或伪造参数扩大名单。
- 工具运行时绑定后端提供的 `agentId/userId/sessionId`，这些身份不由模型填写。
- Agent 句柄释放时取消并等待工作，再撤销局部注册和子作用域；全局工具由其插件持有。
- 作用域用于同进程可信插件的能力路由，不是操作系统沙箱。角色若授予一个多操作工具，就是允许该工具的全部操作；写审批仍沿用全局执行策略。

局部扩展可以通过作用域上下文注册，并随作用域关闭撤销：

```java
var child = parentScope.child("reviewer", Set.of("skill", "read_tool_result"));
var context = child.context();
context.register(localTool); // 工具名必须在继承名单内
context.beforeModel("teaching-style", contributor); // 同名段覆盖祖先
context.interceptTools(localPolicy);                  // 与祖先策略叠加
context.onToolExecution(localListener);               // 观察自身及后代
```

局部上下文只负责工具、提示词和策略等贡献；基础服务与 Loop 工厂仍由应用插件管理器装配。

## 日志与恢复

默认存储位置：

```text
D:/Gode Harness/
├─ config/harness-plugins.json
└─ sessions/
   ├─ <父会话 UUID>/session.jsonl
   └─ subagents/<子会话 UUID>/session.jsonl
```

使用 `GODE_DATA_DIR` 或 `GODE_SESSION_ROOT` 时沿用现有路径覆盖规则。父日志保留 `subagent/linked`、`subagent/state`、`subagent/notified` 和实际模型可见的完成通知；Fork 还在父、子日志记录 `subagent/forked`（身份和种子边界）。子日志保存历史种子及自己的完整步骤、消息、工具与压缩事件。父子关系包含创建时的工具名单。旧 Spawn 日志无需转换。

恢复父会话时重建子任务目录和已保存结果。没有结算证据的任务标为 `interrupted`，不自动重新执行。明确 `send` 才继续原子会话；恢复工具调用缺失结果时沿用已有中断修复机制，不重放历史工具。恢复后的工具名单取创建时名单与当前角色名单的交集。角色或日志缺失时拒绝继续。

子会话不会出现在普通桌面聊天列表和主会话全文索引中。完成结果在父聊天中可见；完整子日志保留在磁盘上。

## 插件配置加载

未提供配置文件时保持内置默认装配，并启用子 Agent。配置仅覆盖列出的条目，未列出条目保留默认行为。

配置文件默认读取 `D:/Gode Harness/config/harness-plugins.json`。也可以在 IDEA 设置：

```dotenv
GODE_HARNESS_PLUGINS_FILE=/path/to/gode-harness/gode-server/config/harness-plugins.example.json
```

参考仓库中的 `gode-server/config/harness-plugins.example.json`。本次不会自动创建或覆盖你的实际配置文件。最小示例：

```json
{
  "plugins": [
    {"id":"tool-echo","enabled":false},
    {"id":"subagents","enabled":true,"config":{"maxConcurrent":3,"maxDepth":1,"timeoutMs":180000}}
  ]
}
```

`profiles` 可配置角色 ID、提示词、工具名单和步骤上限；配置该数组会替换默认角色集合。模型只能选择配置中的角色 ID，不能通过工具参数更改提示词、权限或模型地址。

装配过程：

1. 读取并严格校验配置；拒绝重复 ID、未知字段、未知插件和错误类型。
2. 用 `PluginCatalog` 查找宿主批准的工厂，未启用的可选插件不构造、不执行 `apply`。
3. 递归解析插件依赖与类型化服务依赖，检测缺失、禁用和循环依赖。
4. 先启动依赖，再启动消费者；Loop 依赖已经装配的基础能力与工具。
5. 本批失败时逆序回滚本批；退出时由同一个 `PluginManager` 逆序关闭。

模型、存储、压缩和 Loop 的提供方选择继续使用已有 `GODE_MODEL_ADAPTER`、`GODE_SESSION_STORAGE`、`GODE_CONTEXT_COMPACTION`、`GODE_AGENT_LOOP`。把这些变量选中的必需提供方在配置里禁用会明确报错。写审批和结果大小管理插件也是必需项；是否审批仍使用已有策略设置。

已有工具插件 ID：`tool-echo`、`tool-execution-log`、`session-history`、`editor-tools`、`workbench-plugin-tools`、`learning-tools`、`learning-practice`、`tool-result-size`、`task-and-approval`、`user-questions`、`skills`、`subagents`。

扩展插件可以由宿主注册工厂，也可以在受信任的应用 classpath 上实现 `HarnessPluginModule` 并通过 `META-INF/services/com.gode.domain.agent.service.runtime.plugin.load.HarnessPluginModule` 发现。模块负责登记工厂及服务导出元数据，配置决定实际启用；没有任意类名反射入口。

本次是启动时配置装配。修改配置后需要重启后端；不包含运行时热更新、外部 JAR 下载或 npm 插件市场。底层运行时插件仍与桌面插件库中生成的界面组件分开。

## 文件与原版对应

| Gode 文件/目录 | 职责 | DSH 参考 |
| --- | --- | --- |
| domain `runtime/scope/AgentCapabilityScope` | 作用域继承、局部生命周期、可信工具入口 | `core/scope/src/store.ts`、`core/scope/src/index.ts` |
| domain `runtime/scope/ScopedAgentFactory` | 为应用创建带作用域的 Agent 句柄 | `core/agent-loop` 的 Agent 上下文 |
| domain `runtime/subagent/` | 角色、受管理任务、子会话、控制工具 | `subagent/subagent`、`subagent-spawn-in-process`、`tool-subagent` |
| domain `runtime/subagent/ForkSessionSeed`、`ForkAgentTool` | 已结束轮次快照和 Fork 创建入口 | `subagent/subagent-fork-in-process/src/index.ts` 的 `completedTurnPrefix` |
| domain `runtime/session/SessionLog.seed` | 验证并持久化原始事件种子 | `agents.create({seed})` 的子会话初始化 |
| domain `runtime/plugin/load/` | 配置计划、工厂目录、依赖装配、classpath SPI | `boot/app-boot`、配置与插件组合 |
| app `desktop/plugin/HarnessPluginSettings` | 读取配置及装配具体参数 | Host 配置读取 |
| infrastructure `session/plugin/JsonlSessionStoragePlugin` | 持有父、子日志存储和文件锁 | `session/session-persistence` |

当前实现进程内 Spawn 和 Fork，尚未提供远程后端、独立子任务模型路由和子任务管理侧栏。角色工具范围、上下文快照、任务生命周期和恢复约束已经接进实际聊天链路。

## 验证

`mvn test` 使用隔离目录和本地假模型验证：作用域覆盖及越权拒绝、依赖解析和回滚、真正并行的子调用、取消收尾、超时、任务恢复与明确继续、失败前不执行、JSONL 往返、真实 Spring 配置装配、桌面 HTTP 派发和模型重新绑定。Fork 另覆盖已结束轮次边界、压缩替换、首轮空历史、快照隔离、继承任务与信箱不重放、失败结果不回退旧回答、恢复后继续原快照及持久化失败。测试不访问真实模型、力扣或用户数据。
