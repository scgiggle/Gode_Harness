# 笔记工具与错题本

本次参考旧版 `gode` 的笔记能力和错题本业务，接入当前 Harness Loop，没有迁回 Google ADK、旧 Agent 编排、MyBatis 或旧 MCP Cookie 配置。

## 功能与使用

- `leetcode_notes`：读取当前题目的力扣个人笔记，新建或修改指定笔记。同题支持多篇；修改携带读取时的真实笔记 ID 和版本，冲突时返回最新云端内容，不直接覆盖。实际读写复用 Electron 已有登录会话和 `leetcode-notes.cjs`。
- `mistake_book`：查询、收录、追加复盘、标记未掌握、标记已掌握、删除。只在用户要求时写入；普通分析不自动收录，也不把本地错题本当作力扣官方笔记。
- 左侧「错题本」：状态只有「未掌握 / 已掌握」，支持全部筛选；搜索题目、标签和易错点，查看历次复盘、失败用例、代码快照及关联提交；顶部加号收录当前题目。原有待复习和复习中记录统一归为未掌握，复盘历史保留。
- 手动收录会附带当前代码和可用的正式提交结果，填写错误概述后保存。历史提交不会批量导入，正式提交失败也不会在未经请求时自动生成 AI 复盘。

对话示例：

```text
读取 two-sum 的个人笔记，整理一下我之前记过的易错点。
把我们刚才总结的解题思路另存为这道题的新笔记。
把这次错误整理进错题本，写上失败原因和复习计划。
列出我未掌握的错题，优先看看哈希表相关的。
把这道错题标记为已掌握。
```

明确修改某篇笔记时，Agent 先读取列表和正文，取得 ID/version 后再保存。新建结果不确定时禁止自动重试，须刷新并核对。云端笔记的接口限制和保存前版本检查沿用 [工作台说明](workbench.md#力扣个人笔记)。

## 目录与职责

```text
gode-server/
├─ gode-server-domain/src/main/java/com/gode/domain/learning/
│  ├─ adapter/port/ILearningAccountPort.java      # 本轮可信账号
│  ├─ notes/adapter/port/ILeetcodeNotesPort.java  # 个人笔记外部能力契约
│  └─ mistake/
│     ├─ model/                                 # 错题、复盘、草稿和分页模型
│     ├─ adapter/repository/IMistakeBookRepository.java
│     └─ service/MistakeBookService.java         # 同题合并、幂等、归属和状态规则
├─ gode-server-infrastructure/src/main/java/com/gode/infrastructure/adapter/learning/
│  ├─ desktop/DesktopLearningBridge.java         # Java ↔ Electron 工具任务关联
│  ├─ mistake/H2MistakeBookRepository.java        # 学习数据库与事务
│  └─ tool/
│     ├─ LearningToolsPlugin.java                # 插件注册入口
│     ├─ LeetcodeNotesTool.java                  # 模型协议 → 笔记能力
│     ├─ MistakeBookTool.java                    # 模型协议 → 错题业务
│     └─ LearningToolSupport.java                # 适配层参数与结果转换
├─ gode-server-trigger/src/main/java/com/gode/trigger/http/MistakeBookController.java
└─ gode-server-app/src/main/java/com/gode/desktop/
   ├─ DesktopBackendConfiguration.java           # Bean、仓储及工具插件装配
   └─ DesktopChatServer.java                     # 本机认证、流及路由

gode-workbench/
├─ electron/learning/learning-client.cjs          # 桌面账号绑定、受限请求及刷新通知
├─ electron/loop-chat.cjs                         # NDJSON 桌面任务及结果回传
├─ src/lib/learning/                             # 页面类型与错题本请求状态
└─ src/components/learning/MistakeBookPanel.tsx   # 列表、收录、复盘及复习操作
```

业务规则不放到 `ReactLoopAgent`、`App.tsx` 或工具协议类中；工具只适配调用，生命周期仍由现有 `PluginManager` 管理。

## 调用链

笔记：模型选择 `leetcode_notes` → Java 工具 → `ILeetcodeNotesPort` → `DesktopLearningBridge` 发出本轮 NDJSON 任务 → Electron 使用当前账号请求力扣 → `/api/chat/desktop-tool-result` 回传 → 工具结果写入会话日志 → 模型继续回答。任务校验 requestId、sessionId、一次性 taskId；取消请求会通知桌面并等待结算确认，任务终结或会话结束后拒绝迟到结果，不重放旧日志中的写入。超时、未知结果及重复保存保护见 [工具超时与写入可靠性](tool-timeout-reliability.md)。

错题：模型选择 `mistake_book` 或页面发起受限 IPC → `MistakeBookService` → `IMistakeBookRepository` → H2。主记录和本次复盘在同一事务写入；同账号同题仅一个主记录，每次新复盘将状态重置为未掌握（`pending`），已掌握对应 `mastered`。旧数据库的 `reviewing` 在读取和筛选时按 `pending` 处理，不删除历史。重复提交同一保存标识不追加历史；重复标记已掌握不增加次数。删除主记录时级联删除复盘。

账号由 Electron 主进程绑定到本轮，模型不能提供 userId/owner。未登录时使用本机 `local` 空间，登录后使用 `leetcode:<slug>`；两者及不同力扣账号分别保存，不自动迁移。账号切换会取消当前回复。聊天历史仍沿用现有个人桌面会话机制，并非多租户服务。

## 持久化与启动

学习工具现通过插件接入执行前策略：笔记操作检查桌面登录绑定，可选 `GODE_AGENT_LEARNING_READ_ONLY=true` 禁止 Agent 学习工具写入。默认关闭只读限制；见 [工具执行拦截](tool-interception.md)。Agent 保存笔记或修改错题本默认还需在聊天卡片中允许本次操作，读取不审批；页面手动操作沿用原接口，见 [持久任务清单与交互式审批](tasks-and-approval.md)。

默认数据库：`D:/Gode Harness/learning/mistakes.mv.db`，不写到题库数据库或项目源码目录。`GODE_DATA_DIR` 改变统一根目录；`GODE_LEARNING_DATA_DIR` 可单独改变学习目录。`mistake_entry` 保存错题主记录，`mistake_review` 保存逐次复盘，均有明确账号归属。手动填写中的复盘草稿保存在原桌面 Session 的 localStorage 中。

笔记仍直接写入力扣，Cookie 不传给 Java、模型或页面。工具参数和结果会按既有规则进入本机会话日志，其中可能包括用户要求分析的个人笔记和复盘正文。

在 IDEA 重新编译并运行 `com.gode.Application`，完全退出桌面后重新 `npm run dev`。无需新增 Cookie 环境变量或打包安装程序。

验证：Java reactor `mvn -DskipTests compile`，桌面 `node node_modules/typescript/bin/tsc --noEmit`，`node --test scripts/learning-tools.test.cjs scripts/leetcode-notes.test.cjs scripts/leetcode-solutions.test.cjs scripts/leetcode-solution-comments.test.cjs scripts/leetcode-submission-history.test.cjs`。完整隔离验证使用真实 Java Loop、临时 H2 和模拟模型/力扣接口，覆盖笔记工具、错题保存和复盘、状态变化、账号隔离、重启恢复及删除；没有写入真实用户云端笔记。
