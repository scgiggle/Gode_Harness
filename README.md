# Gode Harness

**面向力扣（LeetCode）的 AI 刷题桌面工作台**，参考 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 的 Agent 思想构建，支持个性化定制插件等。集成力扣题库、代码编辑、运行提交和 AI 辅助学习：左侧选题，中间编码，右侧与 AI 协作。该桌面工作台和力扣网页数据保持同步。

![编码工作台](image/workbench.png)

## 功能

| 功能         | 支持内容                                                         |
| ------------ | ---------------------------------------------------------------- |
| 刷题         | 题库搜索与筛选、力扣登录与进度同步、运行用例、提交与历史记录     |
| AI 辅助      | 思路提示、代码检查、Diff 修改确认、相似题推荐、历史对话          |
| 学习记录     | 力扣笔记、本地错题本、失败复盘、学习记忆                         |
| Skill 与插件 | Skill 按需加载与管理，通过对话创建界面小工具                     |
| Agent 内核   | ReAct Loop、工具并行与审批、子 Agent、上下文压缩、会话恢复、OTel |

## 启动

准备 **JDK 17、Maven、Node.js 22+**。

1. IDEA 打开 `gode-server/pom.xml`，运行 `gode-server-app` 中的 `com.gode.Application`。
2. 在项目根目录执行：

```powershell
cd gode-workbench
npm install
npm run dev
```

## 使用

<details>
<summary><strong>连接模型</strong></summary>

左下角 **工作台设置 → 模型连接**，填写 API 地址、Key 和模型，点击 **测试连接 → 保存配置**。支持 Chat Completions 兼容服务。

![模型设置](image/model-settings.png)

</details>

<details>
<summary><strong>选题与提交</strong></summary>

在题库搜索、筛选并打开题目。下方选择测试用例，点击三角按钮运行；编辑器右上角可正式提交，结果和历史记录在下方查看。**运行与提交需先左下角点击小人按钮登录力扣，目前仅支持验证码和账号密码登录**。

![题库](image/catalog.png)

![编码与测试用例](image/coding-and-cases.png)

账号面板的 **快速同步** 更新最近提交涉及的题目，**完整同步** 校准全部题目状态。

</details>

<details>
<summary><strong>AI 对话与代码修改</strong></summary>

可以直接问：`读取当前代码，检查边界条件，用 Diff 展示修改，等我确认后再应用。`

![代码修改确认](image/editor-diff.png)

点击 **接受修改** 才会应用。工具卡片可展开查看详情；右上角 **＋** 新建会话，历史按钮恢复旧对话。生成中可停止，也可发送补充要求。

</details>

<details>
<summary><strong>题解、笔记与错题</strong></summary>

题目左侧切换 **题解**，点击条目在中间阅读，支持多语言代码、图片、视频和评论。

![题解阅读](image/solutions-reader.png)

**笔记** 自动保留本地草稿，登录后点击 **保存到力扣** 同步。最左侧 **错题本 → ＋** 收录当前题目，整理复盘并标记掌握状态。

| 题目笔记                             | 错题本                              |
| ------------------------------------ | ----------------------------------- |
| ![题目笔记](image/problem-notes.png) | ![错题复盘](image/mistake-book.png) |

</details>

<details>
<summary><strong>相似题与学习记忆</strong></summary>

最左侧 **官方相似题** 可直接打开关联题，也可让 AI 推荐 1–3 道并点击回答中的链接跳转。告诉助手 `以后用 Java，先给提示`，可在 **学习记忆** 查看和删除偏好。

| 相似题                                | 学习记忆                               |
| ------------------------------------- | -------------------------------------- |
| ![相似题](image/similar-problems.png) | ![学习记忆](image/learning-memory.png) |

</details>

<details>
<summary><strong>Skill 与界面插件</strong></summary>

打开最左侧 **Skill 库**，选择指令并点击 **在对话中使用**；也可直接输入 `/leetcode-coach 检查当前代码`。支持启停，本地 Skill 可删除。

![Skill 库](image/skills.png)

想扩展界面，可以发送：`创建一个 25 分钟专注计时器，放在中间独立标签页，支持开始、暂停和重置，请实际安装。`

![插件库与生成的计时器](image/plugin-library.png)

核对审批参数并点击 **允许本次** 后安装。插件库可启停、删除和重新打开；支持独立标签页、悬浮窗口、聊天输入框上方和编辑器下方。

</details>

## 技术与数据

**桌面：** Electron、React、TypeScript、Monaco Editor。

**后端：** Java 17、Spring Boot、DDD、H2、SQLite FTS5、JSONL、OpenTelemetry。

`gode-server/` 为后端，`gode-workbench/` 为桌面，`image/` 为使用截图。

Windows 默认数据目录为 `D:\Gode Harness`，可用 `GODE_DATA_DIR` 修改。模型配置、登录状态和会话日志保存在本机，请勿上传。

开源协议：[MIT](LICENSE)。
