# Gode Harness

参考 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 思想构建的 **AI 算法学习桌面工作台**。将力扣题库、代码编辑和 AI 对话放在同一个界面，基于 Java 实现 ReAct Loop、上下文管理、工具调用与多 Agent 协作。

![Gode Harness 编码工作台](image/workbench.png)

上图为真实模型演示：加载解题 Skill → 读取当前编辑器 → 给出简短提示。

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

## 界面预览

截图来自独立演示会话，对话和工具调用均实际执行，未展示个人账号、既有聊天记录或 API Key。

<details>
<summary>题库与分类</summary>

![题库与分类](image/catalog.png)

</details>

<details>
<summary>Skill 库</summary>

![Skill 库](image/skills.png)

</details>

<details>
<summary>模型连接设置</summary>

![模型连接设置](image/model-settings.png)

</details>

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

[桌面使用](docs/harness/workbench.md) · [模型设置](docs/harness/model-settings.md) · [Skill](docs/harness/skills.md) · [界面插件](docs/harness/plugins.md) · [学习功能](docs/harness/learning-coach.md) · [多 Agent](docs/harness/scopes-and-subagents.md) · [底层插件](docs/harness/agent-plugins.md)

开源协议：[MIT](LICENSE)。
