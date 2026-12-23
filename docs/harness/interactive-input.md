# 运行中补充消息与主动询问

桌面继续使用 Java Loop 和本机受认证 IPC，不增加第二个聊天执行器。参考 dsh 的下一步 Inbox 与 `tool-ask-user` 阻塞模式，保持 domain / infrastructure / app / 桌面界面的职责分层。

## 运行中补充消息

回复过程中输入文字，按 Enter 或点击发送箭头，会作为补充消息入箱。停止回复使用旁边的方形按钮。

```text
AI 正在解释代码
  → 用户发送“先只检查边界条件，不要给完整答案”
  → 保存 InboxQueued，界面标记“等待下一步读取”
  → 当前模型请求、完整工具调用组结束
  → 下一步骤原子提交 UserMessage 与 InboxSettled(claimed=true)
  → 新请求从日志派生上下文，包含补充要求
```

已经发出的模型请求保持原样。即使当前回复没有工具调用，只要还有补充输入，Loop 也会继续下一步。接近收尾时的入箱与正常结束检查共用锁；不能再接收时明确拒绝，界面保留输入供重发。

每次补充输入沿用当前题目和“附带代码”选项。最多排队 16 条，每条沿用普通聊天的内容长度限制。停止、达到步骤上限或执行失败时，未领取消息结算为未执行；恢复历史仍能查看，但不会在重启后自动执行。已领取的消息和已完成输出继续保留。

目前只提供“下一步补充”，没有额外的下一轮队列、修改或删除排队消息接口。其他 Loop 默认拒绝补充输入，需要实现 `AgentDriver.steer` 才能接入。

## 主动询问用户

模型遇到缺少信息或需要选择时，可调用 `ask_user_question`。每次 1 到 3 个问题，每题支持单选、多选和自由文本；用户可以回答或跳过整次提问。

```text
模型调用 ask_user_question
  → UserQuestionService 记录 QuestionRequested
  → 当前聊天流展示问题卡片
  → 工具异步等待，停止按钮仍可使用
  → 用户明确提交
  → 校验会话、请求、问题身份及全部答案
  → 记录 QuestionResolved
  → 答案作为普通工具结果交回模型
  → Loop 继续解释或执行
```

示例提示：

> 请先调用 ask_user_question，询问我是需要提示还是检查代码；等我选择后再继续。

模型决定是否调用工具，界面不会为普通文字中的问句自动生成卡片。没有默认选中答案，没有超时后自动作答；跳过表示没有提供答案。问题答复不授予写入权限，保存笔记等仍使用原有审批。

停止、断开或重启会取消未完成提问，旧卡片不能重新提交。答案会随会话日志保存，重新打开可查看。当前实现阻塞式问答，尚未加入 dsh 的 timed 问答及超时后接收迟到答复的模式。

## 代码入口

后端路径相对于 `gode-server/`：

| 位置 | 职责 |
| --- | --- |
| domain `service/runtime/session/SessionInbox` | 排队、批量领取及取消的日志事实 |
| domain `service/runtime/ReactLoopAgent` | 步骤边界领取输入，结束时防止遗漏 |
| domain `service/runtime/agent/AgentHandle` | 拒绝已取消或释放实例上的补充输入 |
| domain `model/valobj/interaction/` | 问题与答案的不可变值对象 |
| domain `adapter/port/IUserQuestionPort` | 工具与人类问答服务之间的接口 |
| domain `service/runtime/interaction/` | 提问服务、校验和 `AskUserQuestionTool` |
| domain `service/runtime/plugin/builtin/UserQuestionsPlugin` | 注册提问工具 |
| domain `service/runtime/session/InterruptedSessionRecovery` | 中断后的提问、信箱结算 |
| app `desktop/DesktopChatServer` | `steer`、`question` 接口和实时／历史视图 |
| app `desktop/DesktopBackendConfiguration` | 装配问答服务和工具插件 |

桌面链路为 `ChatPanel` / `UserQuestionCard` → `useLoopChat` → `electron/loop-chat.cjs` → Java。IPC 只允许可信主窗口使用；问答与补充消息绑定原活跃请求的后端连接。

## 验证

`InteractiveRuntimeTest` 使用可控制的假模型及临时日志验证步骤追加、工具组边界、取消、答案校验、跳过、写盘失败和中断恢复。完整回归运行 `mvn test`。桌面可按上方提示触发提问，或在生成较长回复时发送补充消息；停止后重新打开会话核对历史。
