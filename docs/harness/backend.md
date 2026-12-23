# Harness 后端启动

统一入口：`gode-server/gode-server-app/src/main/java/com/gode/Application.java`。
原命令行入口已删除，桌面脚本不再启动、编译或关闭 Java。

聊天通过 `AgentRegistry` 调用配置选中的 Loop 插件，默认 `react-loop`。模型、会话存储和上下文压缩也由能力插件提供。接口、目录和生命周期见 [Harness 运行时插件](agent-plugins.md)。

可选 OTel 追踪与指标通过独立插件提供，默认关闭；本地监控启动、IDEA 变量及查看方式见 [运行观察](observability.md)。

## IDEA 配置

重新加载 Maven 工程，选择 JDK 17+，为 `com.gode.Application` 创建 Application 运行配置，
classpath module 选 `gode-harness-server-app`，直接启动即可。模型在桌面「工作台设置 → 模型连接」填写，支持获取模型、测试连接和保存，详见[模型设置](model-settings.md)。

兼容旧配置：本机尚未保存模型时，仍可在 Environment variables 表格中填写：

```dotenv
GODE_LLM_ENDPOINT=http://127.0.0.1:8317/v1/chat/completions
GODE_LLM_API_KEY=填写你的Key
GODE_LLM_MODEL=填写服务实际支持的模型名
GODE_LLM_MAX_TOKENS=2048
GODE_COMPACTION_ENABLED=false
```

这些变量由 `LoopChatSettings` 通过 `System.getenv()` 读取；`.env`、`.env.local` 不会自动读取。
IDEA 支持单行粘贴时可用分号分隔。不填写 `Bearer ` 前缀，不共享含真实 Key 的运行配置。
保存到本机的配置优先于上方模型变量。通过界面修改后下一轮生效，无需重启；只修改环境变量时仍需重启后端，且不会覆盖已保存配置。

## 服务装配与启动

```text
Application
  → Spring 容器（只扫描 com.gode.desktop）
  → HarnessRuntimeConfiguration
      → PluginManager / 模型插件 / 存储插件 / 压缩插件
  → DesktopBackendConfiguration
      → 模型设置 / 业务工具插件 / Loop 插件
      → DesktopChatServer  127.0.0.1:8093
      → CatalogServer      127.0.0.1:8092
      → 发布 backend-connection.json
```

沿用现有 JDK HTTP 接口和 NDJSON 协议，Spring 负责生命周期，不额外启动 Tomcat。
当前 Maven 工程只有 app、trigger、domain、infrastructure 四个模块，不需要 MySQL。
模型配置由本机文件优先、`GODE_LLM_*` 兼容回退，没有旧 `AI_*` 或 `DB_*` 配置依赖。
现有接口：`/api/chat/status`、`/api/chat/history`、`/api/chat/open`、`/api/chat/turn`、`/api/chat/cancel`、`/api/chat/approval`，
以及 `/api/catalog/status`、`/api/catalog/sync`、`/api/catalog/problems`、`/api/catalog/detail`。
运行中补充输入使用 `POST /api/chat/steer`，提问答复使用 `POST /api/chat/question`，二者均校验当前会话与活跃请求，见 [运行中补充消息与主动询问](interactive-input.md)。
模型设置接口为 `POST /api/chat/model-settings/{get,models,test,save}`，沿用本机桥接认证，不向浏览器开放。

两个服务全部启动后才发布连接文件。Windows 默认文件位置为
`D:/Gode Harness/backend-connection.json`，Electron 主进程每次请求重新读取。
文件只有本机端口和随机桥接令牌，不含模型 API Key；不会交给 React 页面。
正常停止 Spring 时先撤销连接信息，再关闭服务、插件、日志和线程池。
异常退出遗留的文件会在下次成功启动时替换；重复启动遇到端口占用会失败，不接管其他进程。

## 桌面运行

先运行后端，再执行：

```powershell
cd gode-workbench
npm run dev
```

两者互相独立。关闭桌面不会停止 IDEA 后端；桌面先打开时会显示未连接提示，后端启动后可重试。
力扣登录 Cookie 与本地练习状态的存储方式不变。

## 可选环境变量

| 变量 | 默认值 / 含义 |
| --- | --- |
| `GODE_AGENT_LOOP` | `react-loop`，选择 Agent 执行流程插件 |
| `GODE_MODEL_ADAPTER` | `chat-completions`，选择模型协议提供方 |
| `GODE_SESSION_STORAGE` | `session-jsonl`，选择会话存储提供方 |
| `GODE_CONTEXT_COMPACTION` | `compaction-basic`，选择上下文压缩提供方，启停仍由模型设置控制 |
| `GODE_MODEL_IO_THREADS` | `2`，模型插件的 IO 线程池大小，范围 `1..64` |
| `GODE_LLM_MAX_TOKENS` | `2048`，回复上限 |
| `GODE_LLM_REASONING_EFFORT` | 不指定，由模型服务决定 |
| `GODE_LLM_MAX_TOKENS_FIELD` | `max_tokens`，可按协议改为 `max_completion_tokens` |
| `GODE_LLM_INCLUDE_USAGE` | `true` |
| `GODE_LLM_REPLAY_REASONING` | `false` |
| `GODE_LLM_ASSUME_MISSING_CACHE_ZERO` | `true` |
| `GODE_LLM_CONNECT_TIMEOUT_SECONDS` | `10` |
| `GODE_LLM_HEADERS_TIMEOUT_SECONDS` | `60` |
| `GODE_LLM_IDLE_TIMEOUT_SECONDS` | `60` |
| `GODE_LOOP_MAX_STEPS` | `12` |
| `GODE_TOOL_MAX_PARALLEL` | `4`，单个步骤的工具并发上限，范围 `1..16`，`1` 为串行 |
| `GODE_AGENT_WRITE_APPROVAL` | `true`，Agent 修改笔记、错题本、工作台插件或 Skill 文件前等待本次审批 |
| `GODE_CHAT_PORT` | `8093`，桌面自动发现 |
| `GODE_CATALOG_PORT` | `8092`，桌面自动发现 |
| `GODE_DATA_DIR` | Windows 默认 `D:/Gode Harness`，桌面与后端统一数据根目录 |
| `GODE_SESSION_ROOT` | `<数据根目录>/sessions` |
| `GODE_HISTORY_INDEX_DIR` | `<数据根目录>/search`，历史检索的 SQLite FTS5 派生索引，首次搜索创建 |
| `GODE_CATALOG_DATA_DIR` | `<数据根目录>/catalog` |
| `GODE_PLUGIN_ROOT` | `<数据根目录>/plugins` |
| `GODE_SKILL_ROOT` | `<数据根目录>/skills`，自定义 Skill 目录 |
| `GODE_SKILL_MAX_ENTRIES` | `128`，Skill 目录上限，范围 `1..1024` |
| `GODE_SKILL_MAX_FILE_BYTES` | `262144`，Skill 正文和资源单文件字节上限 |

默认目录不依赖 IDEA 工作目录或源码位置。修改 `GODE_DATA_DIR` 时，IDEA 后端和桌面进程需要
配置同一个值；单项路径变量优先级更高，之前显式设置过旧路径的，需要删除或调整。
macOS/Linux 未配置时使用系统应用数据目录下的 `Gode Harness`。
桌面开发隔离参数 `--user-data-dir` 仅覆盖 Electron 用户数据，不改变后端目录和连接文件。

Windows 数据目录：

```text
D:/Gode Harness/
├─ config/model.json             # 模型地址、API Key 及模型参数，保存后创建
├─ catalog/leetcode.mv.db          # H2 题库
├─ sessions/<id>/session.jsonl     # 聊天、工具及上下文事件
├─ search/session-search.db        # 历史会话全文索引，可从日志重建
├─ plugins/<id>.json              # 插件源码与启用状态
├─ skills/<name>/SKILL.md          # 自定义 Skill，可含 references 等参考资料
├─ leetcode-progress/             # 各账号的题目进度缓存
├─ Session/                       # 登录 Cookie、代码、笔记、界面及插件状态
└─ backend-connection.json        # 后端运行期间的连接信息
```

历史检索工具 `session_search` / `session_event_read` 默认注册，详见[历史会话检索](session-history.md)。
编辑器工具 `read_editor` / `propose_editor_edit` 默认注册，实际修改须在桌面 Diff 中确认，详见[编辑器工具](editor-tools.md)。

本机旧数据已在应用停止时复制并逐文件校验，原位置保留备份。其他机器升级时，应先停止桌面和
后端，将仓库 `.gode` 下的 `catalog`、`sessions`、`plugins`，以及旧 `%APPDATA%/Gode Harness`
下的 `Session`、`leetcode-progress` 复制到新根目录。不要覆盖已有的不同数据；确认后再启动。
Cookie 能否继续使用取决于同一 Windows 用户的系统加密，不应用于跨机器迁移登录态。

高级隔离场景可用 `GODE_BACKEND_CONNECTION_FILE` 指定连接文件的绝对路径，Java 与 Electron
需要指向同一文件；日常启动无需配置。也可指定 `GODE_CHAT_TOKEN`，不指定时后端每次生成。

## 上下文压缩

自动压缩默认开启，上下文窗口默认 `128000`；应在界面高级设置中按实际模型调整。也可用下方环境变量配置兼容默认值：

```dotenv
GODE_COMPACTION_ENABLED=true
GODE_COMPACTION_CONTEXT_WINDOW=128000
GODE_COMPACTION_THRESHOLD_RATIO=0.8
GODE_COMPACTION_HEADROOM_TOKENS=4096
GODE_COMPACTION_RETAIN_TOKENS=8192
GODE_COMPACTION_SUMMARY_MAX_TOKENS=2048
```

窗口大小按实际模型填写。摘要使用同一模型服务；运行前工具结果裁剪、主动摘要和服务端确认超限后的恢复
继续沿用已有 Loop 逻辑，不改变日志格式。

## 日志和工具

会话写入 `D:/Gode Harness/sessions/<sessionId>/session.jsonl`，同目录 `session.lock` 防止多个进程同时写入。
文件首行为版本及会话 header，之后每行保存一个提交批次；成功写盘后才向桌面确认消息。
重启从历史恢复，中断轮次按原有恢复逻辑补记，不重跑历史工具。

会话独立于题目，切题不新建 session；「新对话」创建新 session。
`POST /api/chat/history` 接收可选整数 `offset`，按更新时间返回最多 50 项及 `hasMore`、`nextOffset`。
标题来自首条真实用户消息，预览来自最后一条用户或助手文本；摘要、系统提示和附带代码不会混进列表。
历史读取不会启动 Loop、执行工具或取得日志写锁；单个损坏日志会标记不可打开，不影响其他会话。
`open` 携带 `sessionId` 可恢复选中的会话，旧按题创建的日志同样保留并可查。

IDEA 控制台显示启动、插件与工具执行日志。聊天界面显示实时文本和工具状态；
完整历史、工具结果、裁剪及压缩事件以 JSONL 为准。
任务清单与审批请求、决定也保存在同一会话日志，重启恢复不会自动放行未完成审批，见 [持久任务清单与交互式审批](tasks-and-approval.md)。
工具插件包括 `EchoToolPlugin`（`echo`、`uppercase`）、`ToolExecutionLogPlugin`、
`SkillPlugin`（`skill`、`read_skill_resource`、`write_skill`），以及界面插件、笔记和错题本等业务工具。
Skill 先提供轻量目录，正文和参考资料按需读取，见 [Skill 按需加载](skills.md)。当前没有 MCP 适配；编辑器运行和提交由 Electron
直接请求力扣。同一桌面后端同时执行一轮聊天请求。
