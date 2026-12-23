# OpenTelemetry 运行观察

## 能看到什么

现在支持 Java Harness 的 Trace 和 Metric。每轮对话产生一条独立调用链，通过 `session.id` 关联同一个历史会话的多轮对话。`agent.role=root/subagent` 区分用户轮次和子任务，子任务保留独立 Trace，并通过 Span Link 关联本次派发所在的父步骤。

```text
agent.turn                         一轮对话的总耗时
└─ agent.step                      一个模型步骤
   ├─ context.prepare              发现工具、补充请求前上下文
   ├─ context.compaction           压缩检查、裁剪或摘要，可能直接 skipped
   │  └─ model.request             摘要模型，purpose=summary
   ├─ model.request                普通聊天，purpose=chat，attempt=1
   ├─ context.compaction           可选：服务端超限后的恢复
   ├─ model.request                可选：恢复后的重发，attempt=2
   ├─ tool.queue                   批内等待准入，reason=scheduler
   ├─ tool.classify                准入前的并发安全分类
   ├─ tool.validate                分类时的参数解析与校验
   ├─ tool.invoke                  工具准备、审批、执行、后置处理和有序提交
   │  ├─ tool.prepare              前置准备总耗时
   │  ├─ tool.validate             执行前再次解析与校验，phase=prepare
   │  ├─ tool.classify             准备完成后的并发安全复查
   │  ├─ tool.interceptor          每个策略的 before / after / retain
   │  ├─ tool.listener             每个监听器的 started / completed / failed
   │  ├─ tool.queue                reason=exclusive_barrier / worker / ordered_commit
   │  ├─ tool.dispatch             派发的执行体及其异步等待
   │  └─ tool.complete             后置策略、正文保留与最终监听通知
   └─ tool.invoke                  可并行；仍挂在相同 step 下
      └─ tool.dispatch
```

工具 `dispatch` 包含执行体内部的网络和交互等待，并不等于 CPU 时间。`invoke` 还可能包含等待前一个工具有序提交的时间。前置审批已拒绝或参数校验已短路时，不生成 `tool.dispatch`；派发时发生取消或工具停用仍可能阻止执行。用户审批和 `ask_user_question` 的等待还会生成独立 `user.wait`，以 `gode.wait.kind=approval/question` 区分。等待 Span 与整体耗时重叠，不能相加。

## 工具内部阶段

新增阶段都携带 `tool.name` 和 `tool.call.id`，用于对应同一次调用。并发分类在准入前以及前置策略结束后都会执行，`gode.tool.concurrency=parallel/exclusive` 表示当次判断；分类包含参数预检，因此一次调用可以出现多次 `tool.validate`。`gode.tool.phase=classification/prepare` 区分预检和实际执行前的校验。初次分类还没有 `tool.invoke`，挂在当前步骤下；准入后的各阶段显式挂在对应工具下，不依赖跨线程的当前 Span。子 Agent 的派发 Link 仍指向父步骤，不会被工具阶段替换。

`tool.prepare` 包含校验、前置监听和前置策略的异步等待；`tool.complete` 包含后置策略、正文保留及最终监听。它们与各细分 Span 的区间会重叠，不能相加。各细分阶段在 `tool.invoke` 下并列关联，不额外改写审批与提问原有的父级。

每次实际调用拦截器都会产生一条 `tool.interceptor`，`gode.tool.phase=before/after/retain` 表示方法，`gode.tool.interceptor` 是实现类名，`gode.tool.index` 是本次快照中的顺序。`gode.tool.decision` 表示 allow/ask/deny/cancel/accept/block。索引从 0 开始，类名与索引仅用于 Trace，不进入指标标签。匿名/隐藏类名可能随构建变化，不作为持久插件 ID。前置 Ask 的 Span 在策略返回 Ask 时就结束，审批等待仍由独立 `user.wait` 表示，不把点击等待计成该策略本身的耗时。

异步回调完成后才结束阶段，异常结束也记录分类码。deny/block 标记 `blocked`，Cancel 标记 `cancelled`，不设置 ERROR。监听器异常或 retain 失败会在对应子阶段记录 error，但保留原来的隔离或正文回退；因此子阶段有 error 并不代表整个工具失败，更不代表写入被回滚。`tool.prepare` 返回短路结果时标记 skipped，最终原因仍查看 `tool.invoke` 与具体校验/策略记录。

调度等待统一使用 `tool.queue`，按 `gode.tool.wait.reason` 区分：

| reason | 起止边界 |
|---|---|
| scheduler | 整批可调度到当前调用获准开始准备；包含前面调用的准备、提交、并发名额/独占屏障以及准入分类所占的时间，不能全归因于线程池 |
| exclusive_barrier | 前置策略结束后重新判为独占，等待此前已经运行的执行体结算；没有等待时不生成 |
| worker | 提交工作线程任务前到工作线程开始执行；不包含 prepare 和工具执行体耗时 |
| ordered_commit | 执行体结算后到轮到当前调用提交；后面的工具先完成时，仍等待前面的结果按模型顺序处理 |

取消、未派发和异常路径也会结束已经创建的等待 Span，active 最终应归零。工具整体调用数仍只筛选 `gode.operation=tool.invoke`；新增阶段不能再计入整体调用次数。

仪表盘新增 Tool scheduling waits、Tool phase duration 和 Tool phase errors 面板。等待和阶段耗时展示进程启动以来的平均值，少量样本也可显示；按 service、role、tool、phase/reason 分组。阶段错误面板统计内部失败，不等同于工具整体失败。具体哪个拦截器或监听器慢，请在 Trace 中展开对应记录；其类名不放入 Metric，避免增加不受控的时间序列。

这些埋点没有拆分模型 HTTP 的 DNS、TCP、TLS、上游计算耗时，也不上传输入输出正文。历史 Trace 不会补出新增阶段，需要重启 Application 并产生新调用。

用户拒绝、权限拒绝或结果被策略屏蔽记为 `blocked`，取消记为 `cancelled`；审批服务不可用、参数错误和执行异常仍记为 `error`。正常拒绝不再设置 OTel ERROR 状态或增加工具错误计数。

模型同时记录请求总耗时、首个非空输出增量的等待时间、结束原因、错误分类和已报告的 Token。首次输出可能是文本、思考或工具参数，不等于首个网络字节或第一个可见文字。`gode.runtime.first_text` 只计非空文本增量：模型级记录本次请求的等待，轮次级记录从用户轮次开始到首个回答文字的等待，包含之前的模型、工具和人工等待。没有文本的轮次不生成该直方图样本；它衡量后端收到文字，不包括前端绘制耗时。

`context.prepare` 通过 phase 区分压缩前准备和实际请求构造，覆盖工具 Schema 发现、上下文贡献及消息派生。协议编码与网络传输计入模型请求。

自动压缩、仅工具结果裁剪和超限恢复会在同一次 `context.compaction` Span 中记录 `gode.context.tokens_before` / `tokens_after`，成功后补充 `gode.context.reduction_ratio = 1 - after / before`。前值在任何裁剪之前采集，后值在实际检查点提交之后，用同一工具定义快照重新计量当前可见输入；两者包含工具 Schema，均为本地估算，不是模型服务计费 Token。

`gode.context.tokens_before` / `tokens_after` 两个直方图只为 `compacted`、`pruned`、`recovered` 且前后值完整、前值大于零的操作成对记录。跳过可在 Trace 看到相同的前后值，但不计入压缩收益；失败或取消不伪造成功后值，也不计入平均压缩比例。监控失败不会改变已经成功提交的摘要结果。

仪表盘的 Context estimates before / after 显示进程启动以来成功操作的平均前后估算量；Context reduction 显示 `1 - sum(after) / sum(before)`，按输入规模加权。两图按服务、压缩模式和主/子角色分组，避免隔离测试服务混进正式服务的比例。没有成功样本时保持空白，不补写0；若输入实际增长，可显示负的缩减比例。每次具体操作的比例请查看对应 Trace，历史 Span 不补写新字段。

## 本地启动

先启动 Docker Desktop 的 Linux 引擎，在项目根目录执行：

```powershell
docker compose -f .\gode-server\observability\compose.yaml up -d
```

这一步只启动本地监控服务，不打包桌面或 Java。Grafana 为 `http://127.0.0.1:3000`，初始账号和密码均为 `admin`。监控服务仅绑定本机端口。

在 IDEA 的 `com.gode.Application` 运行配置中，把以下内容加到 Environment variables：

```dotenv
GODE_OTEL_ENABLED=true
OTEL_SERVICE_NAME=gode-harness
OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4318
OTEL_METRIC_EXPORT_INTERVAL=5000
```

单行粘贴格式：

```text
GODE_OTEL_ENABLED=true;OTEL_SERVICE_NAME=gode-harness;OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4318;OTEL_METRIC_EXPORT_INTERVAL=5000
```

重新启动 Application，再在桌面发起一次对话。追踪通常在结束后的数秒内出现；指标还需要等待导出间隔与监控端处理。首次拉取监控镜像可能较慢。

关闭采集时设 `GODE_OTEL_ENABLED=false` 并重启 Java。监控服务停止命令：

```powershell
docker compose -f .\gode-server\observability\compose.yaml down
```

默认监控数据在 `D:\Gode Harness\observability`，`down` 保留数据。需要更换盘符或在 macOS/Linux 运行时，在执行 Compose 的终端先设置宿主目录，例如：

```powershell
$env:GODE_OTEL_DATA_DIR = 'E:/Gode Harness/observability'
```

Compose 的目录变量和 Java 的采集变量是两套配置。Application 通过 `System.getenv()` 读取变量，不会自动读取项目 `.env`。`GODE_DATA_DIR` 不改变这个独立监控容器的路径。

## 查看追踪和图表

1. Grafana 左侧进入 Explore，选择 Tempo 数据源。
2. 输入控制台输出的 `traceId` 查询，或用 TraceQL 搜索：

   ```traceql
   { resource.service.name = "gode-harness" && name = "agent.turn" }
   ```

   按会话检索：

   ```traceql
   { span.session.id = "替换为会话ID" }
   ```

3. 展开调用链，比较 `model.request`、`tool.invoke`、`tool.dispatch` 的时间区间。并行执行体会在时间轴上重叠。
   子 Agent 根 Span 含 `parent.session.id`、`subagent.task.id`、`parent.tool.call.id` 和 `parent.trace.id`，还带有指向父步骤的 Span Link。可搜索 `{ span.parent.session.id = "父会话ID" }`，或按 `parent.trace.id` 找出本轮子调用链。每次结束后 send 继续执行使用新的派发关联；运行中追加消息不会改写当前子轮次的 Link。根轮次的角色不会根据 agentId 字符串推测。
4. 在 Dashboards → New → Import 中导入 [`gode-runtime-dashboard.json`](../../gode-server/observability/gode-runtime-dashboard.json)，选择本地 Prometheus 数据源，即可查看对话耗时、模型延迟、并发、工具耗时、Token 和用量缺失情况。

也可在 Explore 选择 Prometheus，直接查询：

```promql
# 当前用户轮次；子任务独立统计，不把内部执行当成用户请求
sum(gode_runtime_active{gode_operation="agent.turn",agent_role="root"})

# 当前子 Agent 轮次
sum(gode_runtime_active{gode_operation="agent.turn",agent_role="subagent"})

# 一轮对话的平均耗时，秒
sum(rate(gode_runtime_duration_seconds_sum{gode_operation="agent.turn",agent_role="root"}[5m]))
/
sum(rate(gode_runtime_duration_seconds_count{gode_operation="agent.turn",agent_role="root"}[5m]))

# 模型 P95 请求耗时，按聊天/摘要区分
histogram_quantile(0.95, sum by (le, gode_model_purpose) (
  rate(gode_runtime_duration_seconds_bucket{gode_operation="model.request"}[5m])
))

# 按模型、用途、Token 类型查看累计值
sum by (gen_ai_request_model, gode_model_purpose, gode_token_type) (gode_model_tokens_total)
```

刚启动时样本不足，`rate` 可能暂时没有数据。所有图表读取实际采集数据，没有预置演示数据。若外接其他 Collector 修改了指标名称转换规则，应相应调整 PromQL。

更新后重启 Application，并重新导入项目里的仪表盘 JSON。旧的历史指标没有 `agent_role` 标签，无法准确补分主、子轮次；新版用户轮次面板只展示重启后带角色的数据。Token 面板按角色展示，两种角色都应计入整体消耗，不要只统计主 Agent。Trace 关联和会话 ID 不作为 Metric 标签，避免高基数。

## Token 使用条件

在桌面「模型连接」勾选「请求流式用量统计」，保存。使用纯环境变量配置模型且尚未保存界面设置时，可设置 `GODE_LLM_INCLUDE_USAGE=true`。

模型服务必须实际返回用量；监控不会根据文字长度假造消耗。现在默认开启用量请求，缓存字段缺失时仅在输入换算中按零参与计算，字段本身保留 null，不会补写虚构的缓存计数。可设置 `GODE_LLM_ASSUME_MISSING_CACHE_ZERO=false` 恢复严格拆分模式；此时缺少缓存读写明细可能不生成 `TokenUsage`。聊天区也可查看已持久化用量，见 [Token 与缓存统计](token-usage.md)。

`gode.model.usage_reports` 按 `gode.usage.reported=true/false` 统计是否获得了可用用量。没有报告时显示缺失，不把缺失当成零 Token。重复的累计 Usage 分片只采用最终快照，不会逐片相加。聊天与摘要分别以 `purpose=chat/summary` 统计，重发请求逐次计量。

`gode.model.tokens` 的 `gode.token.type`：

| 类型 | 意义 |
|---|---|
| input_uncached | 未缓存输入 |
| output | 输出总量 |
| cache_read / cache_write | 服务报告的缓存读写量，未知时不产生这一点 |
| reasoning | 服务报告的思考量，通常是 output 的子集 |

不要直接把所有类型相加，尤其 `reasoning` 不能再次加到 `output`。当前没有配置模型价格和费用计算。普通模型用量导出到监控端，不新增会话日志里的用量事件。

## 架构与可靠性

### 模型输入输出的本地关联

启用 OTel 时，模型输入输出的本地快照默认开启，无需额外设置记录开关。在 IDEA 的 Application 环境变量中保持：

```dotenv
GODE_OTEL_ENABLED=true
```

重启后，每次聊天、摘要和超限重发分别生成一个本地 JSON 记录，默认目录为 `D:\Gode Harness\model-calls`。目录遵循 `GODE_DATA_DIR`；也可单独设置 `GODE_MODEL_RECORDING_ROOT`。这份诊断副本不参与会话恢复，也不会写回模型上下文。

采集范围是走 `TelemetryLlmCall` 的主/子 Agent 对话、摘要及重试。模型列表查询、连接探测和未接入该入口的独立辅助调用，不会因此自动获得 Trace 或快照。

在 Grafana 展开 `model.request`，查找以下字段：

| 字段 | 含义 |
|---|---|
| `gode.model.record.id` | 本次调用的记录 ID，对应同名 `.json` 文件 |
| `gode.model.record.file` | 本地文件完整路径，可复制到资源管理器打开；不是公开 HTTP 地址 |
| `gode.model.record.status` | `queued` 已进入后台写入队列；`dropped` 队列已满或已关闭；`capture_error` 快照生成失败 |
| `gode.model.record.input_format` | `chat-completions` 为适配器编码正文；`normalized-request` 为协议无关的请求快照 |
| `gode.model.record.truncated` | 记录经过大小限制，不能当作完整输入输出 |
| `gode.model.record.redacted` | 常见凭据经过脱敏，不能直接当作原样回放请求 |

本地 JSON 中保存相同的 `traceId` / `spanId`，以及会话、模型、用途、尝试次数、请求和组装后的输出。正文不上传到 Tempo 或 Prometheus，不进入 Span Attributes 或 Metric 标签；只有关联信息进入 Trace。`queued` 不等于已写入磁盘：文件通常稍后出现，后续磁盘故障只记录本地警告，不修改已结束的 Span。

Chat Completions 在长期记忆等装饰器完成注入后，捕获与 HTTP BodyPublisher 使用的同一份编码正文，包含 messages、tools 和实际协议参数，不包含 HTTP 地址、API Key 配置或认证头。`requestStage=encoded` 只证明已构造正文，不证明请求一定到达服务端；取消发生在发送前也可能留下快照。其他适配器未实现观察转发时，保留 `normalized-request` 标记，不能声称是逐字节网络请求。

正常完成保存最终组装的文本、公开推理内容、工具调用和用量；取消、流式错误保存已观察到的有界部分输出，标记 `partial`。不记录原始异常消息或堆栈。对常见结构化凭据、Bearer/Basic、sk- 密钥和明文凭据赋值进行尽力脱敏；不能保证识别自然语言中的所有个人信息或秘密。需要关闭本地快照时，设置 `GODE_MODEL_RECORDING_ENABLED=false` 并重启 Application。

文件使用同目录临时文件和移动提交，后台队列有上限，满时丢弃诊断副本，不重试模型或影响对话。默认单条最多 262144 字节、保留 7 天、最多 1000 个文件；在后续成功写入时清理本目录中属于本格式的旧记录，不递归清理其他目录，不跟随文件链接。强制退出可能丢失队列里的记录，关闭时最多等 3 秒排空；这不是可靠审计存储。

| 环境变量 | 默认值 |
|---|---|
| `GODE_MODEL_RECORDING_ENABLED` | `true`，需同时开启 OTel；显式设为 `false` 可关闭本地快照 |
| `GODE_MODEL_RECORDING_ROOT` | 数据根目录下 `model-calls` |
| `GODE_MODEL_RECORDING_MAX_BYTES` | `262144`，允许 16384..4194304 |
| `GODE_MODEL_RECORDING_RETENTION_DAYS` | `7`，允许 1..365 |
| `GODE_MODEL_RECORDING_MAX_FILES` | `1000`，允许 1..10000 |
| `GODE_MODEL_RECORDING_QUEUE_CAPACITY` | `32`，允许 1..128 |

历史 Trace 无法补出输入输出。记录默认保留窗口比 Trace 短，文件过期后，旧 Trace 的记录路径可能不再存在。

```text
domain/adapter/port/IRuntimeTelemetry
  ← infrastructure/adapter/telemetry/OtelRuntimeTelemetry
  ← infrastructure/adapter/telemetry/OpenTelemetryPlugin
  ← app/desktop/HarnessRuntimeConfiguration
```

- 领域层只引用观察端口，不依赖 OTel SDK；可替换实现或使用 `NoopTelemetryPlugin`。
- 监控提供方由同一个 PluginManager 启动。Loop 声明 TELEMETRY 服务依赖；退出先收尾 Loop，再关闭监控资源。
- 父操作显式传递，不依赖跨线程的当前 Span；并行工具、异步摘要以及多个会话不会串链。
- SDK 不注册全局 Provider，不需要 `-javaagent`。此配置只消费本文列出的环境变量，不自动启用所有 OTel 自动配置项。
- Span 异步批量导出，队列上限 2048；单次传输超时 3 秒，关闭最多等待 5 秒。Collector 离线不阻断对话，但数据可能丢失；不提供持久导出队列或崩溃后的补传。
- 每次操作只结束一次；取消标记 cancelled，普通工具/模型失败标记 error。工具错误可能被后续模型处理，所以工具出错不一定导致整轮失败。
- Trace 字段采用白名单，不含消息正文、思考正文、工具参数/结果、HTTP 地址、Key、Cookie 或异常堆栈。Span 保留关联 ID；高基数会话/调用 ID 不作为 Metric 标签。
- 监控是独立副本，不修改 `session.jsonl`，不参与上下文构造、历史恢复或重试决策。

与 DSH 一样，观察能力与采集策略分离，资源跟随插件生命周期、导出失败不影响执行。这里先实现本地性能 Trace 和 Metric，并未照搬 DSH 的完整会话事件上传、反馈授权或产品行为分析。

## 配置项

| 环境变量 | 默认值 |
|---|---|
| GODE_OTEL_ENABLED | false |
| OTEL_SERVICE_NAME | gode-harness |
| OTEL_EXPORTER_OTLP_ENDPOINT | http://127.0.0.1:4318；基础地址，自动追加 /v1/traces 和 /v1/metrics |
| OTEL_EXPORTER_OTLP_TRACES_ENDPOINT | 未填时由基础地址生成；填写时必须是完整 HTTP 接口 |
| OTEL_EXPORTER_OTLP_METRICS_ENDPOINT | 同上 |
| OTEL_METRIC_EXPORT_INTERVAL | 30000 毫秒，允许 1000..3600000 |
| GODE_OTEL_TRACE_SAMPLE_RATIO | 1，允许 0..1；只影响 Trace，Metric 继续采集 |

默认关闭时不会创建监控线程或网络传输。尚未接入 Java 日志到 OTel Logs 的管线，也没有重启后的 Trace 重建；原会话日志与控制台日志继续使用原来的机制。
