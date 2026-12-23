# 聊天 Token 与缓存用量

聊天输入框上方折叠显示「总消耗」和「最近一轮」，数值均为输入＋输出的总 Token。点击展开，分别查看会话累计、最近一轮的输入 Token、输出 Token、Cache Token（缓存命中的输入 Token）。不显示缓存写入和推理明细。没有已报告数据时显示「—」，部分用量缺失时以「*」标记。

## 数据链路

`ChatCompletionsUsageDecoder` → `StreamChunk.Usage` → `LlmCallResult.usage` → `ReactLoopAgent` 追加 `SessionEventData.ModelUsage` → `SessionTokenUsage` → 桌面 NDJSON `usage` / 打开会话接口 → `TokenUsageBar`。

- 每次模型请求只记录最终快照，重复的流式累计 usage 不累加。上下文超限后的重试是另一实际调用，独立记录。
- 最近一轮按日志中的 `TurnStart` / `TurnEnd` 划分，汇总该轮全部步骤、重试请求及成功摘要；工具执行本身不产生模型 Token。运行中追加并在同轮读取的消息仍属于同一轮。
- 子 Agent 结束本次执行后，在父会话持久化 `SubagentUsage`，包含发起该次执行的父轮次、子会话、本次新增日志区间和已报告用量，与子任务终态原子提交。主会话累计与对应父轮次都合并此快照。继续已结束的子 Agent 只统计新增区间；多层子任务逐层汇总，重复区间只计一次。子 Agent 执行中尚未回传用量时以不完整标记提示。
- 新轮次开始后显示该轮的空统计，每次模型调用结束后累加；停止或失败后保留已报告用量。模型名称仍保留在统计数据中。未报告的调用不按零消耗处理。
- 用量从原始事件日志统计；裁剪和摘要替换历史消息不会减少累计消耗。重启后可恢复。
- 包含当前会话的主 Agent、子 Agent 普通模型调用与日志中已成功保存的摘要调用。不包含失败摘要、提问建议、模型连接测试。不能当作账号账单总额。
- Fork 继承的历史前缀不在子会话中重复统计。
- 内部 `inputTokens` 不含缓存，页面输入 = 未缓存输入 + 缓存读取 + 缓存写入。总量 = 页面输入 + 输出。推理已经包含在输出，不重复相加。
- 缓存命中率 = 缓存读取 / 页面输入；只有所有已记录调用都报告用量与缓存读取，且没有未统计的旧消息，才显示整体命中率。
- 缺失字段保留 null，展示“未提供”；部分调用未报告时累计为已报告的部分。旧日志没有保存的用量无法补算。
- 升级前的子任务没有父轮次用量快照，保留原日志，不自动改写历史；统计标为不完整，不把缺失的子任务用量当成零。新版子任务快照可随父会话恢复，不依赖重新打开子会话文件。
- KV 命中是服务方报告的缓存 Token，应用不能直接查看模型服务器的内部 KV 缓存。

## 模型配置

新配置默认启用“请求流式用量统计”（`stream_options.include_usage=true`）。已有配置保留原选择；如果未启用，在模型设置中勾选后保存。服务方必须支持并返回 usage，界面才有数值。

默认 `GODE_LLM_ASSUME_MISSING_CACHE_ZERO=true`，仅在换算未缓存输入时把缺失的缓存字段按零参与运算，原字段仍是 null。这样常见的 OpenAI 兼容接口只返回 `cached_tokens`、没有 `cache_write_tokens` 时，不会丢弃整份用量。可显式设置为 false 恢复严格模式；缓存读写字段不全时严格模式将忽略整份 usage。

支持标准 `prompt_tokens_details.cached_tokens`、`cache_write_tokens`、`completion_tokens_details.reasoning_tokens`，以及 DeepSeek 顶层 `prompt_cache_hit_tokens` / `prompt_cache_miss_tokens`。不估算金额，不虚构服务方未返回的命中数据。
