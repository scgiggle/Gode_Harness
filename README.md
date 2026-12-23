# Gode Harness

参考 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 思想构建的 **AI 算法学习桌面工作台**。将力扣题库、代码编辑和 AI 对话放在同一个界面，基于 Java 实现 ReAct Loop、上下文管理、工具调用与多 Agent 协作。

![Gode Harness 编码工作台](image/workbench.png)

左侧选题，中间编码，右侧与 AI 协作。上图为真实模型演示：加载解题 Skill → 读取当前编辑器 → 给出简短提示。

[启动项目](#本地启动) · [看图使用](#功能与使用截图) · [完整图文指南](docs/harness/user-guide.md)

## 主要功能

| 功能 | 说明 |
| --- | --- |
| 题库与刷题 | 搜索、筛选、查看题目；登录力扣后运行官方示例、提交代码、查看提交记录及性能分布 |
| AI 对话 | 流式回答、跨题聊天、历史会话、运行中追加消息、主动提问与写入审批 |
| 代码辅助 | 读取当前代码、生成修改建议，经 Monaco Diff 确认后应用，校验版本防止覆盖新编辑 |
| 学习记录 | 力扣笔记同步、本地错题本、失败提交复盘、学习记忆及下一步提问建议 |
| 相似题 | 查看官方相似题；AI 结合难度、通过状态和相似性推荐 1–3 道，点击在工作台打开 |
| Skill 与插件 | Skill 按需加载、创建与管理；通过对话生成界面插件，支持独立标签页和悬浮窗口 |
| Agent 内核 | 工具校验与拦截、并行调度、超时取消；子 Agent 的 Spawn、Fork 与结构化结果 |
| 会话与监控 | JSONL 事件日志恢复、SQLite FTS5 历史检索、上下文裁剪与摘要压缩；可选 OTel 追踪和 Token 统计 |

## 本地启动

准备 **JDK 17、Maven、Node.js 22+**。开发时分别启动 Java 后端和 Electron 桌面。

**1. 启动后端**

在 IDEA 中打开 `gode-server/pom.xml`，加载 Maven 依赖，使用 JDK 17 运行：

```text
gode-server-app/src/main/java/com/gode/Application.java
```

**2. 启动桌面**

在项目根目录打开终端：

```powershell
cd gode-workbench
npm install
npm run dev
```

之后启动只需 `npm run dev`，会自动打开桌面窗口。

**3. 配置并使用**

- 左下角 **设置 → 模型连接**：填写兼容 Chat Completions 的 API 地址、Key 和模型名称，测试连接后保存，无需配置模型环境变量。
- 首次打开自动同步题库，题目正文按需加载；运行和提交需要先登录力扣账号。
- 在对话中可尝试：“检查当前代码的边界问题”“推荐两道我尚未通过的相似题”“以后请用 Java 解答”。检查代码时勾选“附带代码”，或让助手读取编辑器。
- 日常使用不需要 Docker；查看 Grafana 监控时再启动[监控服务](docs/harness/observability.md)。

## 功能与使用截图

截图来自独立演示目录，使用公开题目和专门创建的示例笔记、错题及插件，没有使用个人账号或既有聊天记录。AI 回答、工具调用和插件安装均实际执行；截图不含 API Key。点击图片可查看大图。

### 1. 连接模型

左下角 **工作台设置 → 模型连接**，填写 API 地址与 Key，获取或手填模型名称，依次点击 **测试连接 → 保存配置**。使用兼容 Chat Completions 的服务即可；模型列表接口不可用时可手填模型 ID。

![模型连接设置：API 地址、模型选择、测试连接和保存配置](image/model-settings.png)

### 2. 选题、编码与判题

最左侧 **题目资源管理器** 支持按名称、编号和难度筛选，展开分类后点击题目。题目在左侧打开，中间保留编码区域；顶部可切换语言，分栏边界可拖动。

![题库：搜索、难度筛选与分类目录](image/catalog.png)

在下方 **测试用例** 选择用例，点击旁边的三角按钮运行；结果显示在 **测试结果**。编辑器右上角的 **提交到力扣** 会产生正式提交，之后可查看 **提交结果 / 提交记录**。运行与提交需要先在左下角登录力扣。

![编码与测试：语言选择、当前代码、多个测试用例及结果入口](image/coding-and-cases.png)

登录、快速同步和完整同步的区别见[账号使用说明](docs/harness/user-guide.md#2-连接力扣与同步状态)。

### 3. 与 AI 一起分析、修改代码

在右侧输入问题，或点击 **提示 / 检查代码 / 其他解法 / 相似题** 填入问题。**附带代码** 默认关闭；检查代码时可勾选，也可以明确要求助手读取当前编辑器。

例如发送：`读取当前代码，检查边界条件，用 Diff 展示修改，等我确认后再应用。`

![代码 Diff：查看原代码与建议代码，接受或拒绝修改](image/editor-diff.png)

**接受修改** 后才应用；**拒绝** 保留原代码。生成期间输入框为空时按钮用于停止，填写补充要求后可继续发送。同一会话可以切换不同题目。

工具卡片可展开查看参数、结果和耗时；右上角的历史按钮可恢复或删除旧会话。[查看对话、历史与 Token 截图](docs/harness/user-guide.md#4-ai-对话历史与用量)。

### 4. 阅读题解，整理笔记和错题

题目左侧切到 **题解**，点击条目在中间独立标签页阅读。支持代码语言切换，图片、视频和评论按实际题解内容及接口可用性加载。

![题解阅读：左侧题解列表，中间显示官方题解与多语言代码](image/solutions-reader.png)

切到 **笔记** 即可记录思路，本地笔记自动保留；登录后可选择云端笔记，点击 **保存到力扣** 才同步正文。最左侧 **错题本 → ＋** 可收录当前题目，填写复盘后保存，并标记 **已掌握 / 未掌握**。

| 题目笔记 | 错题复盘 |
| --- | --- |
| ![笔记：本地笔记与登录同步入口](image/problem-notes.png) | ![错题本：错误概述、复盘分析与复习计划](image/mistake-book.png) |

### 5. 找下一道题，保留学习偏好

最左侧 **官方相似题** 直接列出当前题目的官方关联题；右侧对话中要求推荐时，AI 会结合相似性、难度及已知通过状态选择 **1–3 道**，点击返回的题目链接即可在工作台打开。

告诉助手 `以后请默认使用 Java，先给提示再给答案`，可在最左侧 **学习记忆** 查看和删除已保存的偏好，新会话也可使用。[查看相似题与记忆截图](docs/harness/user-guide.md#8-相似题与学习记忆)。

### 6. 使用 Skill，通过对话创建界面插件

最左侧 **Skill 库** 可搜索和查看指令，点击 **在对话中使用** 将 `/名称` 填入输入框，补充问题后发送。支持启停，本地 Skill 还可删除。[查看 Skill 列表与详情](docs/harness/user-guide.md#9-skill-库)。

想扩展界面，可发送：`创建一个 25 分钟专注计时器，放在中间独立标签页，支持开始、暂停和重置，请实际安装。`

![界面插件：对话生成并安装计时器，左侧管理启停，中间独立标签页使用](image/plugin-library.png)

出现审批卡时先核对参数，点击 **允许本次** 后才安装。最左侧 **插件库** 可启用、停用、删除或重新打开插件；也支持放在聊天输入框上方、编辑器下方或应用内悬浮窗口。[查看审批与插件使用说明](docs/harness/user-guide.md#10-通过对话创建插件)。

更完整的按钮说明、示例提问、Token 用量、失败提交复盘、任务清单和子 Agent 用法见 **[完整图文指南](docs/harness/user-guide.md)**。

## 技术与目录

**桌面：** Electron、React、TypeScript、Monaco Editor。

**后端：** Java 17、Spring Boot、H2、SQLite FTS5、JSONL、OpenTelemetry。

```text
gode-harness/
├─ gode-server/
│  ├─ gode-server-app/             # 启动入口、用例编排与依赖装配
│  ├─ gode-server-trigger/         # 请求适配
│  ├─ gode-server-domain/          # Agent、会话、学习与题库领域
│  └─ gode-server-infrastructure/  # 模型协议、数据库与外部接口
├─ gode-workbench/                 # Electron 主进程与 React 界面
├─ image/                          # README 使用截图
└─ docs/harness/                   # 详细使用与实现说明
```

采用 DDD 分层，`trigger / infrastructure → domain`，由 `app` 装配。Loop、模型适配、会话存储和压缩策略通过接口与插件生命周期管理。

## 数据与打包

Windows 默认数据目录为 `D:\Gode Harness`，包含题库、会话日志、笔记草稿、错题、学习记忆、Skill、插件及登录状态。可通过 `GODE_DATA_DIR` 修改，开发时前后端需设置为同一目录。模型配置保存在 `config/model.json`，不要将个人数据目录提交到仓库。

在 `gode-workbench` 执行 `npm run desktop:dist` 可生成内置 Java 后端和运行环境的 Windows 安装包，使用者无需安装开发工具。详见[Windows 打包](docs/harness/installer.md)；macOS 构建和验证限制见 [macOS 说明](docs/harness/macos.md)。

## 更多说明

[图文使用指南](docs/harness/user-guide.md) · [桌面使用](docs/harness/workbench.md) · [模型设置](docs/harness/model-settings.md) · [Skill](docs/harness/skills.md) · [界面插件](docs/harness/plugins.md) · [学习功能](docs/harness/learning-coach.md) · [多 Agent](docs/harness/scopes-and-subagents.md) · [底层插件](docs/harness/agent-plugins.md)

开源协议：[MIT](LICENSE)。
