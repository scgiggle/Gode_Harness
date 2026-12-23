# 学习闭环：复盘、推荐、长期记忆、提问建议

在 IDEA 重新运行 `com.gode.Application`，重启桌面开发进程即可使用，无需打包。模型使用工作台设置中保存的当前配置；复盘和提问建议各增加一次独立的模型请求，不执行工具，不创建聊天会话。

## 使用

1. **失败提交自动复盘**：正式提交返回答案错误、编译错误、运行错误、超时、超内存或超输出限制后，后台生成草稿。在提交结果中点击“查看并收录”，修改分析后点击“保存复盘”。判题服务异常、示例运行、成功提交不触发。使用当次提交的代码、题目和判题结果快照，提交后继续改代码不影响本次分析。失败可重试生成，无需重新提交力扣。
2. **练习推荐**：在聊天输入框上方点击“相似题”，或直接要求推荐下一道练习。`practice_recommend` 提供最多 12 道真实候选，包含官方相似关系、标签交集、难度、会员限制和当前账号的缓存通过状态，由当前对话模型结合用户要求选择 1–3 道，说明理由，以题目链接返回。点击链接在工作台切换题目并保留当前对话，不打开浏览器。默认优先尚未通过、非会员且难度合适的题，复习或挑战要求可以改变选择；未知状态不能当成未通过。不会额外启动一个推荐模型调用。候选限定为已同步的本地题库；官方查询失败时仅使用标签交集，并向模型明确提示来源降级。错题本里的“官方相似题”仍按官方顺序直接展示，不经过模型排序。
3. **长期学习记忆**：例如发送“以后请用 Java 解答”“我不熟悉动态规划”。只提取明确的学习偏好、自述薄弱点和反复犯错习惯，不从一次判题失败推断能力。新会话按相关性最多注入 5 条，当前要求优先。最左侧活动栏的“学习记忆”独立面板可查看、删除、清空；每个账号最多保留 200 条。实际接收用户消息并成功保存记忆后，通过聊天流发送变更通知，已打开的同账号记忆面板自动静默刷新，不等待模型回答结束；运行中追加消息在被 Loop 领取后同样生效。没有记忆变更或保存失败时不发送成功通知。删除记忆不会删除原来的聊天内容，原聊天中用户明确说过的话仍属于该会话历史。
4. **下一步提问**：输入框底部的“提问建议”复选框控制是否启用，默认开启，选择保存在本机。关闭后隐藏建议，后续回答不再自动请求建议，已发起请求的迟到结果也不会显示。开启时，完整回答后生成 1–2 条针对本轮问答的建议，显示在输入框上方。点击只填入问题，由用户发送。纯问候直接提供两条入门问题，不调用模型；学习问答使用较短输入，并对支持的推理模型使用较低思考强度。停止、失败或达到输出上限的回答不生成建议；建议失败可单独重试，不影响已保存的回答。

## 存储

默认根目录为 `D:\Gode Harness`，`GODE_DATA_DIR` 可覆盖。

| 内容 | 位置 |
| --- | --- |
| 已收录错题、复盘历史 | `learning/mistakes.mv.db` |
| 长期记忆 | `learning/memory.mv.db`，按账号分区 |
| 自动复盘草稿、未保存编辑 | Electron 本地存储，按账号及题目保存最新草稿 |
| 聊天、工具和压缩事件 | 既有 `sessions/<sessionId>/session.jsonl` |
| 提问建议 | 内存中的有限缓存，不追加为聊天消息 |

自动生成草稿不会直接写入错题本，也不会上传为力扣笔记。相同自动草稿内容使用稳定保存编号，重复收录不会追加同一份复盘。学习记忆作为本次模型请求的补充资料，不写入会话日志，也不注入压缩摘要请求。

## 目录分工

```text
gode-server-domain/com/gode/domain/learning/
  coach/adapter/port/ILearningTextModel.java
  coach/service/SubmissionReviewService.java
  coach/service/FollowUpSuggestionService.java
  recommend/adapter/port/ISimilarProblemSource.java
  recommend/service/PracticeRecommendationService.java
  memory/model/LearningMemory.java
  memory/adapter/repository/ILearningMemoryRepository.java
  memory/service/LearningMemoryService.java

gode-server-infrastructure/com/gode/infrastructure/adapter/learning/
  coach/LoopLearningTextModel.java
  recommend/LeetcodeSimilarProblemSource.java
  memory/H2LearningMemoryRepository.java
  memory/LearningMemoryLlmRuntime.java
  tool/PracticeRecommendationTool.java
  tool/LearningPracticePlugin.java

gode-server-trigger/com/gode/trigger/http/LearningCoachController.java
gode-server-app/com/gode/desktop/DesktopBackendConfiguration.java
gode-server-app/com/gode/desktop/DesktopChatServer.java

gode-workbench/
  electron/learning/learning-client.cjs
  src/lib/learning/useAutomaticReview.ts
  src/lib/learning/useFollowUpSuggestions.ts
  src/components/learning/AutomaticReviewStatus.tsx
  src/components/learning/LearningInsights.tsx
  src/components/learning/learning-coach.css
```

领域层负责复盘规则、官方相似题整理和记忆提取；基础设施层适配当前模型、H2、公开力扣接口；触发层适配请求；应用层装配。Electron 主进程注入当前账号，渲染页面及模型不能指定其他账号。官方相似题不依赖个人做题进度。

## 快速验证

- 故意正式提交一个答案错误的解法，判题时修改编辑器代码。草稿收录后应仍显示提交时的代码。
- 生成草稿后先不保存：错题列表不应自动增加。保存后再检查复盘历史。
- 在聊天中发送“以后请先给提示。我不熟悉动态规划”，新建对话后询问相关问题，检查“学习记忆”列表；删除后再次新建会话核对。
- 展开“官方相似题”，核对题目及顺序与力扣官方相似题一致；对话中要求推荐时，检查工具候选里的难度、相似依据和通过状态，最终只推荐 1–3 道，并可点击打开题目，聊天记录保持不变。
- 完整问答后应显示建议问题，点击填入输入框；点击停止回复后不应新增建议。

开发检查：Java `mvn -DskipTests compile`、前端 `node node_modules/typescript/bin/tsc --noEmit`、`node --test scripts/learning-tools.test.cjs scripts/learning-coach.test.cjs`。端到端实测可用独立数据目录和假的 SSE 模型，避免动用真实账号、真实提交与模型额度。
