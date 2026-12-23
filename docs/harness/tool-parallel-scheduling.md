# 工具并行调度

参考 DSH 的 `packages/core/tools/src/batch.ts`、`pipeline.ts`：仅明确声明本次调用可并发的工具执行体重叠；独占调用形成屏障，前后策略和结果按模型顺序处理。

## 默认行为与配置

无需新增配置，单个模型步骤最多同时执行 **4 个工具执行体**。在 IDEA 中 `com.gode.Application` 的环境变量可配置：

```text
GODE_TOOL_MAX_PARALLEL=4
```

范围 `1..16`，设为 `1` 即串行调度。修改后重启 Java 后端，无需打包桌面。这个上限针对本步骤的执行体；等待有序提交结果的卡片仍可能显示“执行中”，不代表其执行体仍占用并发名额。模型必须在同一次回复中提出多个工具调用，调度器才有可并行的任务；模型分多次回复提出的调用仍逐步执行。

| 工具 | 允许并发的操作 | 独占操作 |
| --- | --- | --- |
| `leetcode_notes` | `describe`、`list` | `save` |
| `mistake_book` | `list`、`get` | 保存、开始复习、标记掌握、删除 |
| `workbench_plugin` | `describe`、`list`、`get` | 安装、启用、停用、删除 |
| `read_tool_result` | 分页读取已保存的正文 | — |
| `echo`、`uppercase` | 全部 | — |
| 未声明并发能力的工具或旧运行层 | 无 | 全部 |

部分底层服务保留同步锁，例如插件服务和工具正文文件存储。同批可调度重叠，但具体存储访问可能在内部串行，并不承诺每一种读取都会加速。声明只读也不自动等于可并发；新增工具必须审查其共享依赖并明确声明。

## 调度示例

模型返回 `读 A、读 B、读 C、保存 D、读 E`，并发上限为 2：

1. A、B 同时执行。
2. B 先完成，空位立即启动 C，即使 A 尚未完成。
3. 最终结果仍按 A、B、C 的顺序处理和保存；全部结算、后置处理完成后才启动 D。
4. D 独占执行；D 的结果完成后，才启动 E。
5. 整批工具结果入日志后，按模型顺序追加工具的附加用户上下文，再调用模型。

工具之间的依赖仍由模型按步骤表达。例如先读取笔记取得真实版本，下一步才能根据版本更新；调度器不会为同批调用自动推导参数依赖。

## 代码职责

```text
gode-server-domain/.../agent/
├─ adapter/port/
│  ├─ IToolRuntimePort.java          # plan 默认独占，兼容原有实现
│  └─ ToolCallPlan.java              # 原工具身份快照，prepare / dispatch / complete
├─ model/valobj/runtime/AgentOptions.java  # maxParallelToolCalls
└─ service/runtime/
   ├─ ReactLoopAgent.java            # 可信身份、事件日志、附加上下文和后续模型调用
   └─ tool/
      ├─ RuntimeTool.java            # isConcurrencySafe(arguments)，默认 false
      ├─ DefaultToolRuntime.java     # 参数校验、原注册身份检查、监听快照
      ├─ intercept/ToolExecutionPipeline.java # 有序 before / after / retain
      └─ schedule/ToolCallScheduler.java      # 有界滚动池、屏障、排空、有序提交

gode-server-app/.../desktop/
├─ LoopChatSettings.java             # 读取 GODE_TOOL_MAX_PARALLEL
└─ DesktopChatServer.java            # 多工具流帧串行写出；取消回调在流写锁外执行
```

每批先捕获原工具对象，启动前重新分类，准备之后、真正派发前还会检查取消及原工具是否仍注册、可用。插件停用或同名工具被替换，不允许新对象接替已计划的调用。分类异常、非法参数、不可用或未知工具按独占处理，具体错误仍由正常执行校验返回。

前置策略依次等待完成；只有 `dispatch` 执行体进入工作线程池。`complete` 按模型顺序应用后置策略、取消结算、结果大小管理和最终监听通知，再保存日志。参数校验和并发分类必须无副作用，因为启动前可能重复检查。

## 取消、失败与恢复

- 用户取消后停止启动后续执行体，继续等待已启动调用结算；取消不能撤销已经发生的保存。
- 未派发调用补记 `TOOL_ABORTED_BEFORE_DISPATCH`，桌面沿用“已取消”状态，展开可看到未启动原因。
- 结果未知或调度异常停止补充新任务，排空已启动调用；其余补记 `TOOL_NOT_DISPATCHED`，然后结束本轮并提示核实，不自动重试。
- 普通业务错误返回错误结果，其他已准入的独立调用可继续。严重 Java `Error` 在排空后继续传播。
- 不强行取消工作 Future，也不使用 `shutdownNow` 假装工具已停止。超时仍沿用合作式取消，工具须在实际结算后返回。
- 会话日志格式不变。每个助手工具调用都有对应结果，重启仍从原有事件日志恢复；中断进程的恢复不重放写操作。

## 验证

Java reactor 编译及前端 TypeScript 检查通过。新增 58 项隔离检查使用可控 Future 验证真实重叠、滚动补位、并发上限、写屏障、乱序完成后有序提交、策略顺序、取消排空、未知结果停止补充、参数失败、同名替换拒绝和严重错误传播。原有拦截 37 项、超时与写入可靠性 20 项、结果大小管理 35 项和桌面 Node 49 项回归通过。

隔离桌面使用真实 Java Loop、Electron 和模拟模型/力扣接口，验证两个笔记读取同时在途、上限为 2、首项未结束时滚动补位、写操作等待且只提交一次、保存后才读取下一项、取消所有在途读取并补齐未派发结果，以及后端重启后历史工具记录配对。没有使用真实账号写入，也没有打包安装程序。
