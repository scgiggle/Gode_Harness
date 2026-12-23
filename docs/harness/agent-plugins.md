# Harness 运行时插件

Loop、模型适配器、会话存储、上下文压缩、运行观察以及原有工具插件共用一个 `PluginManager`。应用通过领域接口使用能力，由选中的插件提供实现并负责释放资源。

## 与 dsh 的对应关系

参考原版以下实现：

- `docs/architecture.md`：服务定义、服务提供方与消费方分开。
- `packages/core/agent`、`packages/core/agent-loop`：Agent 接口与具体 Loop 分开，实例由句柄持有。
- `packages/llm/llm`：模型能力通过接口使用。
- `packages/session/session-persistence`：持久化由插件提供。
- `packages/compaction/compaction`、`packages/compaction/compaction-basic`：压缩能力定义与默认策略分开。

Java 保留 DDD 分层和同步 `runTurn`，没有引入 Cordis。这里实现了显式服务依赖、可撤销注册和统一生命周期；已补充配置驱动的依赖加载、Agent 能力作用域和进程内子 Agent；配置修改后仍需重启后端。详见 [作用域、子任务与配置装配](scopes-and-subagents.md)。运行中消息信箱见 [交互输入](interactive-input.md)。

## 当前能力

| 能力 | 领域接口 | 默认插件 ID | 实现与资源归属 |
| --- | --- | --- | --- |
| Agent 执行 | `AgentFactory` / `AgentDriver` | `react-loop` | 创建现有 `ReactLoopAgent`，工厂停用前取消并等待实例收尾 |
| 模型适配 | `ILlmRuntimeFactory` | `chat-completions` | Chat Completions 编解码、HTTP、模型列表及 IO / 定时线程池 |
| 会话存储 | `ISessionRepository` | `session-jsonl` | JSONL 写入、恢复、历史、删除及文件锁 |
| 上下文压缩 | `ICompactionFactory` / `IContextCompaction` | `compaction-basic` | 每个会话独立的计量、工具结果裁剪、摘要及超限恢复 |
| 运行观察 | `IRuntimeTelemetry` | `opentelemetry` | 可选 OTel SDK、异步 Trace / Metric 导出与退出排空；关闭时提供无操作实现 |

工具、执行监听、拦截器、请求前上下文贡献继续通过 `PluginContext` 注册。压缩算法和会话文件格式沿用已有实现，已有聊天无需迁移。

## 目录与职责

以下路径相对于 `gode-server/`：

```text
gode-server-domain/src/main/java/com/gode/domain/agent/
├─ adapter/port/
│  ├─ ILlmRuntimeFactory.java          # 创建模型运行时、发现模型及规范地址
│  ├─ ISessionRepository.java          # 存储与历史操作，不暴露物理文件路径
│  ├─ ICompactionFactory.java          # 创建会话独立压缩策略
│  └─ IContextCompaction.java          # 主动压缩及超限恢复
├─ model/valobj/
│  ├─ runtime/AgentOptions.java
│  └─ llm/LlmRuntimeOptions.java       # 模型连接和协议选项
└─ service/runtime/
   ├─ agent/                          # Agent、Driver、Factory、Registry、Handle
   ├─ ReactLoopAgent.java              # 默认 ReAct 流程
   └─ plugin/
      ├─ HarnessPlugin.java            # ID、插件依赖、服务依赖、apply
      ├─ PluginManager.java            # 启动、依赖检查、回滚与逆序关闭
      ├─ PluginContext.java            # 能力注册、服务导入导出和资源清理
      ├─ PluginCleanupScope.java       # 逆序执行清理动作
      ├─ PluginAssembly.java           # 同一管理器上的一组应用插件
      ├─ PluginSelection.java          # 按 ID 选择唯一提供方
      ├─ capability/                   # 模型、存储、压缩提供方类型
      ├─ service/
      │  ├─ ServiceKey.java            # 名称与接口类型组成服务键
      │  ├─ HarnessServices.java       # 服务及其所属插件的目录
      │  └─ RuntimeServices.java       # MODEL、SESSIONS、COMPACTION、TELEMETRY
      └─ builtin/
         ├─ ReactLoopPlugin.java
         └─ BasicCompactionPlugin.java

gode-server-infrastructure/src/main/java/com/gode/infrastructure/adapter/
├─ llm/plugin/ChatCompletionsModelPlugin.java
├─ llm/chatcompletions/ChatCompletionsRuntimeFactory.java
├─ session/plugin/JsonlSessionStoragePlugin.java
└─ session/JsonlSessionLogStore.java

gode-server-app/src/main/java/com/gode/desktop/
├─ HarnessRuntimeConfiguration.java    # 先选择并启动基础能力插件
├─ DesktopBackendConfiguration.java    # 再装配业务工具、Loop 和桌面服务
├─ model/ModelConfigurationService.java # 使用模型工厂接口，处理设置用例
└─ DesktopChatServer.java              # 使用存储接口及 AgentRegistry
```

原 app `config/LlmRuntimeFactory.java` 的协议装配已移入 infrastructure。`DesktopChatServer` 不再依赖具体 JSONL 类或检查物理日志路径。

## 服务如何连接

提供方在 `apply` 中声明导出：

```java
context.provide(RuntimeServices.COMPACTION, factory);
```

消费方先声明所需服务，然后读取：

```java
@Override
public Set<ServiceKey<?>> requiredServices() {
    return Set.of(RuntimeServices.COMPACTION, RuntimeServices.TELEMETRY);
}

@Override
public void apply(PluginContext context) {
    var compactions = context.require(RuntimeServices.COMPACTION);
    var telemetry = context.require(RuntimeServices.TELEMETRY);
    // 注册 Agent 工厂，在创建会话执行器时使用 compactions。
}
```

管理器在执行消费方 `apply` 前找到服务的所属插件，把它加入消费方依赖。未提供的服务、类型冲突或未声明的读取会明确失败；依赖方存在时禁止先停止提供方。服务与 Agent 工厂在 `apply` 成功后发布，发布失败会撤销本次导出并执行资源清理。

`HarnessServices` 对同一批服务先验证再统一发布；任一名称冲突都不会暴露该批的其他服务。撤销按注册身份匹配，旧清理动作不会误删后来注册的新服务。

Spring 使用 `HarnessServices` 借用已启动的模型和存储服务，这两个 Bean 禁用自动销毁，资源统一由插件关闭。桌面插件通过 `PluginAssembly` 分组管理，仍属于同一个管理器。

## 启动与执行

```text
Application → Spring
  → HarnessRuntimeConfiguration
      → 创建共享注册表与 PluginManager
      → 启动选中的模型、存储、压缩插件
      → 验证约定服务已经导出
  → DesktopBackendConfiguration
      → 通过模型工厂读取本机模型设置
      → 启动工具、监听、拦截与上下文插件
      → 启动选中的 Loop，依赖已安装的能力与工具
      → 启动聊天、题库服务，发布连接文件

新建或恢复聊天
  → ISessionRepository 打开 SessionLog
  → 恢复中断状态，不重放历史工具副作用
  → AgentRegistry.create(AgentCreation)
  → Loop 工厂创建 Driver，返回 AgentHandle

一轮聊天
  → handle.agent().runTurn(input, cancellation, listener)
  → 同一会话互斥，连接本轮取消信号
  → ReactLoopAgent 使用压缩接口、模型接口、工具接口
  → SessionLog 持久化事件
  → AgentListener → 原有 NDJSON → 桌面界面
```

模型设置保存时先构造候选句柄，保存失败清理候选并保留原实例；成功后替换并关闭旧实例。同一会话的多个候选不能并发执行。

正常退出时先关闭桌面请求入口并等待任务结束，再停止 Loop 与业务插件，最后停止基础能力插件。单独停止 Loop 也会先取消并等待其全部 Agent，之后才撤销工厂、服务并逆序清理资源。启动失败只回滚本次装配；批量应用装配失败则清理本批，保留原有基础插件。

`agent.cancel()` 取消当前轮，收尾后可以继续；`handle.close()` 释放实例并拒绝新任务，保留会话日志。执行回调中不能同步关闭自身或停止插件，避免等待自己；可使用 `handle.dispose()` 异步释放。取消为协作式，自定义 Driver 必须响应取消并完成其异步工作。

## 配置与扩展

默认无需新增配置，仍在 IDEA 运行 `com.gode.Application`。可显式选择：

```dotenv
GODE_AGENT_LOOP=react-loop
GODE_MODEL_ADAPTER=chat-completions
GODE_SESSION_STORAGE=session-jsonl
GODE_CONTEXT_COMPACTION=compaction-basic
GODE_MODEL_IO_THREADS=2
```

对应 Spring 属性为 `gode.agent.loop`、`gode.model.adapter`、`gode.session.storage`、`gode.context.compaction` 和 `gode.model.io.threads`。这些是启动时选择；修改后需重启。压缩启停仍由现有模型设置中的开关控制，选择压缩插件不等于强制开启压缩。

当前每类只有上述默认提供方，未知 ID 或同 ID 多个提供方会启动失败。设置一个新 ID 不会自动创建实现。增加提供方可以实现对应领域接口和插件类型，由宿主登记工厂或使用 classpath `HarnessPluginModule` 登记，再按 ID 选择。

新增服务时定义 `ServiceKey<T>`；提供方负责 `provide` 和资源清理，消费方负责声明 `requiredServices`。新增 Loop 时实现 `AgentDriver` 与 `AgentLoopPlugin`，调用 `registerAgentFactory`，聊天入口和前端协议无需引用新的执行类。

本机制用于后端运行时装配，与左侧插件库中由模型生成的界面插件不同。目前没有动态 JAR 加载、界面切换底层提供方或运行中热替换。

## 验证

在 `gode-server` 下用 JDK 17 执行 `mvn clean test`：

- `AgentPluginLifecycleTest`：依赖、回滚、工厂替换、取消收尾、并发启动停止、会话互斥、工具往返及替换压缩提供方。
- `PluginServiceLifecycleTest`：服务导入导出、原子发布、身份撤销、自动依赖及分组装配回滚。
- `ChatCompletionsModelPluginTest`：本地假模型列表、流式请求、凭据隐藏及停止后拒绝使用旧运行时。
- `JsonlSessionStoragePluginTest`：持久化、释放文件锁、重新启动、历史与删除。
- `AgentPluginDesktopTest`：本地 HTTP 流式接口、模型保存失败回滚、模型切换、历史恢复及隔离 Spring 启停。

测试使用临时目录和本地假模型，不访问真实模型、力扣或用户数据。

新加入的作用域、子 Agent 与配置装配的完整流程、使用示例和限制，见 [scopes-and-subagents.md](scopes-and-subagents.md)。
