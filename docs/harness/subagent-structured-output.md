# 子 Agent 结构化结果

Spawn、Fork 和结束后的 `send` 可通过可选 `outputSchema` 指定本次执行的结果格式。省略时沿用文本结果。无需修改模型环境变量或插件配置，重启 IDEA 中的 `com.gode.Application` 后即可使用。

## 聊天中如何尝试

提供一段代码，然后发送：

> 请派发 correctness 子 Agent 检查这段代码。创建时传入 outputSchema，要求结果包含 correct（布尔值）和 issues（字符串数组），两个字段都必填，不允许额外字段。由子 Agent 调用 structured_output 提交结果，最后由你汇总。

若使用 Fork，先正常讨论一轮并等待结束，再要求通过 `fork_agent` 继承此前讨论并提交同样格式的结果。本轮新增代码仍须写进委派任务。

父模型调用 `subagent` 的示例：

```json
{
  "action": "spawn",
  "profile": "correctness",
  "task": "完整题目和代码，以及需要检查的边界条件。",
  "outputSchema": {
    "type": "object",
    "properties": {
      "correct": {"type": "boolean"},
      "issues": {"type": "array", "items": {"type": "string"}}
    },
    "required": ["correct", "issues"],
    "additionalProperties": false
  }
}
```

调用 `fork_agent` 时使用相同的 `profile/task/outputSchema`，去掉 `action`。两种创建方式都立即返回任务 ID。

子模型看到一个只属于自己本次执行的工具 `structured_output`，其参数 Schema 就是上述 `outputSchema`。子模型应调用：

```json
{"correct": false, "issues": ["空数组时访问 nums[0] 会越界"]}
```

父 Agent 在完成通知、`subagent/wait` 或 `list` 中取得：

```json
{
  "status": "completed",
  "result": "",
  "errorCode": null,
  "structured": {
    "correct": false,
    "issues": ["空数组时访问 nums[0] 会越界"]
  }
}
```

示例省略任务身份字段。只调用结果工具时，普通文本 `result` 为空是正常的，应读取 `structured`；父 Agent 仍负责面向用户总结。

## 执行与确认

```text
subagent/spawn 或 fork_agent（outputSchema）
  → 校验 Schema，创建独立子作用域
  → 注册本次专用 structured_output 和提示词
  → 子模型调用 structured_output
  → 校验实际参数
  → 确认已处理补充输入和子任务通知
  → 工具返回请求结束轮次的原始结果
  → 后置拦截、取消判定、结果保留、最终监听全部完成
  → 最终成功才持久化结构化值并确认提交
  → 子轮次成功后，将 structured 与最终状态一起持久化到父日志
  → 父 Agent 领取结果并汇总
```

- 参数格式不正确时返回 `INVALID_TOOL_ARGUMENTS`，模型可在步骤上限内修正后再次提交。
- 指定了结果格式却只输出文字（包括 JSON 字符串）就结束时，任务为 `failed / STRUCTURED_OUTPUT_MISSING`。
- 后置策略拒绝、取消或写盘失败都不会发布一个成功结构化结果。
- 提交从预留开始暂停接收新输入，失败后重新开放；已提交成功后，后面的工具调用被阻止，包括同批调用和提前准备好的调用。
- 捕获工具独占执行，前面的并行工具先结算。多个子 Agent 的 Schema、暂存值、提交状态互相隔离。
- 该工具是宿主内部的结果提交能力，不授予编辑器或其他写入权限；普通分析工具仍按角色和父作用域限制。它只对绑定的子会话可用，普通父 Agent 不会获得该工具。

## 继续与持久化

`outputSchema` 只属于本次 activation，不是子 Agent 永久配置。任务结束后再次 `send`，可提供新的 `outputSchema`，也可省略并恢复文本回答。已经运行的 activation 不允许修改结果格式。

```json
{
  "action": "send",
  "taskId": "子任务 UUID",
  "task": "继续分析复杂度，这次用普通文字回答。"
}
```

继续时重建本次子作用域，撤销旧工具、提示词扩展和提交状态。历史里的旧结构化结果仍是参考资料，不会成为本次结果。文本模式会补充本次输出说明，避免旧历史中的结构化要求继续生效。

仍使用既有路径：`D:/Gode Harness/sessions/subagents/<子会话 UUID>/session.jsonl`，支持现有数据目录覆盖配置。新增事件：

| 事件 | 位置 | 内容 |
| --- | --- | --- |
| `subagent/output-requested` | 子日志 | 本次结果 Schema；文本模式记录 null，仅用于审计 |
| `subagent/structured-result` | 子日志、父日志 | 已确认的结构化值和 taskId；父日志与该次最终状态成批提交 |

重开父会话可读取上次已保存结果，不自动重新执行。下一次执行的 `running` 状态会清除旧结果，避免把旧成功值返回给新失败任务。旧有 Spawn/Fork 状态事件的格式未改变，已有日志不需迁移。

## 支持的格式与限制

根 `type` 必须为 `object`。支持明确的 `object/array/string/number/integer/boolean/null` 类型，以及嵌套 `properties`、`required`、布尔 `additionalProperties`、数组 `items`、`enum/const`、`minLength/maxLength`、`minItems/maxItems`、`minimum/maximum`、`description/title`。

不支持 `$ref`、联合类型、组合 Schema、正则或未知关键词；它们会在启动子任务前被明确拒绝。Schema 上限 32 KiB、结果上限 128 KiB，均按 UTF-8 计算，并限制嵌套和节点数量。字符串长度按 Unicode 码点计数。这是有边界的 JSON Schema 子集，不是完整 JSON Schema 实现。

## 文件与 DSH 对应

| Gode | 职责 | DSH 参考 |
| --- | --- | --- |
| domain `runtime/subagent/structured/StructuredOutputSchema` | Schema 子集与实际值校验 | `packages/core/tools/src/json-schema.ts` |
| domain `runtime/subagent/structured/StructuredSubagentOutput` | 本次局部工具、提示、提交预留、最终确认、终结保护 | `packages/subagent/subagent/src/structured.ts` |
| domain `runtime/subagent/SubagentService` | Spawn/Fork/send、结果状态、持久化、恢复与完成通知 | `packages/subagent/subagent/src/manager.ts`、`activation.ts` |
| domain `runtime/subagent/SubagentTool`、`ForkAgentTool` | 对模型开放可选 outputSchema | Gode 的委派工具封装 |
| domain `model/valobj/session/SessionEventData` | 审计与结构化结果事件 | DSH 会话日志思想 |

DSH 的基础运行时支持结构化契约；其标准委派工具未直接暴露 outputSchema。Gode 在这两个现有工具上增加了该可选参数。当前只覆盖 Gode 的直接工具执行，没有引入 DSH PTC 嵌套执行的外层提交协议。
