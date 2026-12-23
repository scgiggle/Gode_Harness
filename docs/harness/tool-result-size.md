# 工具结果大小管理

接入[工具并行调度](tool-parallel-scheduling.md)后，大小管理仍在每次调用的最终 `complete` 阶段按模型顺序处理；附件定位和恢复读取方式不变。

参考 DSH 的 `packages/spill/spill-policy/src/index.ts`、`retention.ts`：工具返回过大的正文时，先把完整内容存入本地，再把头尾预览、明确的省略提示和恢复地址交给模型。需要细节时读取所需片段，不重新执行原工具。

## 流程

```text
工具执行与超时结算
  → after：完成全部执行后策略、拒绝及正文变换
  → 原始取消状态与错误身份归一化
  → retain：检查本次最终正文的估算大小
      ├─ 小结果 / 禁用 / 不支持的内容块：原样保留
      └─ 超长纯文本：保存全文 → 头尾预览 + 省略字节数 + 恢复提示
  → 最终监听器 → Loop → 会话日志和执行卡片 → 模型

模型需要更多内容
  → read_tool_result(outputId, offset, limit)
  → 只读本会话附件 → 返回片段、nextOffset、hasMore
```

只管理新工具调用的正文。`isError`、`errorCode`、`concludesTurn` 和附加上下文保持原有语义，不把成功保存改为失败，也不把结果未知变成成功。全部 `after` 策略完成之后才保存，因此被拦截的原始正文不会因为本策略而另存到附件中。

存储失败时沿用 DSH 的保守处理：记录不含正文和路径的告警，保留原结果。此时不声称已达到大小限额，也不要求模型重复执行工具。预算使用现有 `HeuristicTokenEstimator`，不是模型的精确 tokenizer。

## 配置

默认启用，每条工具正文最多保留约 **4096 个估算 token**，包含预览、标记及读取提示。在 IDEA 的 `com.gode.Application` 环境变量中可选设置：

```text
GODE_TOOL_RESULT_MAX_TOKENS=4096
```

允许 `512..65536`；`0` 关闭新结果缩略。关闭后仍提供读取工具，以便访问旧会话的已保存结果。无需新增配置即可使用默认值。

文本按原顺序保存，预览保留头尾，省略量按 UTF-8 字节计算，切分不会破坏 emoji。JSON 被截断后可能不再是有效 JSON，因此提示明确说明它只是预览；需要原文时应分页读取，不强行解析预览。

当前本策略只处理全部由 `TextBlock` 组成的正文；其他内容块组合原样保留，未增加图片或二进制处理，也不改动附加上下文。读取工具自身单页受限，不再次缩略、生成新附件或自动遍历所有页。

## 目录与职责

```text
gode-server-domain/src/main/java/com/gode/domain/agent/
├─ adapter/port/IToolOutputStore.java                  # 保存、按会话读取、清理契约
├─ service/runtime/tool/intercept/
│  ├─ ToolExecutionInterceptor.java                    # retain 最终正文接口
│  └─ ToolExecutionPipeline.java                       # 先完成 after，再保留正文
├─ service/runtime/tool/output/
│  ├─ ToolResultSizePolicy.java                        # 预算、头尾、省略提示
│  └─ ReadToolResultTool.java                          # 模型的只读恢复工具
└─ service/runtime/plugin/builtin/ToolResultSizePlugin.java
                                                      # 注册策略和读取工具，停用时撤销

gode-server-infrastructure/.../adapter/tool/output/
└─ FileToolOutputStore.java                            # 原子写入、不可变附件、码点分页

gode-server-app/.../desktop/
├─ DesktopBackendConfiguration.java                    # 配置和统一装配
├─ DesktopChatServer.java                              # 删除会话时清理所属附件
└─ chat/ToolActivityView.java                           # 页面保留头尾，显示恢复提示
```

存储默认位置：

```text
D:/Gode Harness/sessions/<sessionId>/
├─ session.jsonl
└─ tool-results/
   ├─ <outputId>.txt       # 完整的最终文本正文
   └─ <outputId>.json      # 版本、会话、工具、调用 ID、码点数、字节数
```

跟随已有 `GODE_DATA_DIR` / `GODE_SESSION_ROOT`。日志保存预览与恢复地址，完整正文不重复塞进日志；恢复旧会话不会重做原写入。备份时应保留整个会话目录，不能只复制 `session.jsonl`。

读取参数只接受结果 ID、偏移和长度；会话身份由后端注入，不能传文件路径或指定其他会话。偏移单位为 Unicode 码点，`nextOffset` 可直接用于下一页；每页最多 4096 码点，小预算自动降低。读取逐步跳过前文，不把完整大文件重新加载到内存。删除会话后清理所属附件；其他会话、云端笔记和错题数据不受影响。清理失败会记录告警，已删除会话的附件不能通过读取工具继续访问。

## 与上下文裁剪的区别

- 本次大小管理：**单条结果刚产生时**限制发给模型和写入日志的正文，全文另存可恢复。
- 原有工具结果裁剪：**会话上下文逐渐变大时**缩短历史可见工具结果。
- 原有摘要压缩：把较早的连续对话整理为摘要。

三者可以同时工作。本次不重写旧日志，也不改变原有摘要、工具组保护及超限恢复逻辑。

## 例子与验证

模型读取大量个人笔记后收到类似内容：

```text
开头片段...
[... 中间内容已省略，当前仅为头尾预览 ...]
...末尾片段

[工具结果已缩略；省略 ... UTF-8 字节。完整正文已保存：tool-output:<outputId>；
需要原文时调用 read_tool_result，outputId="<outputId>"，offset=0；按 nextOffset 分页读取。]
```

再次读取是本地只读操作，不重新查询力扣，也不会重复保存笔记或新增复盘。

验证包括 Java 编译、TypeScript 检查、35 项大小管理和文件存储断言、原有 37 项拦截断言、20 项超时/写入结算断言及 49 项 Node 回归。真实 Application + Electron + 模拟模型/力扣验证十万字符级笔记、预览预算、头尾读取、日志不重复保存全文、Java 重启后恢复、删除会话清理及其他会话保留。未修改真实账号笔记，未打包安装程序。
