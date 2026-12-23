# Skill 按需加载

参考 DeepSeek Harness 的渐进加载方式：先提供名称和描述，模型确定需要后才读取 `SKILL.md` 正文，正文引用的资料再单独读取。Skill 是任务指令和参考资料；实际操作仍调用已有工具，沿用审批、超时、结果大小和并行规则。

## 使用

重新加载 Maven 并在 IDEA 重启 `com.gode.Application`，桌面刷新或重新运行 `npm run dev`，无需打包。默认包含：

- `leetcode-coach`：题目分析、逐步提示、代码检查。
- `leetcode-review`：错题复盘、整理知识点和后续练习。

可以发送：

```text
请使用 leetcode-coach 检查当前代码，先给提示，不直接给答案。
```

需要检查编辑器代码时勾选「附带代码」。也支持显式调用：

```text
/leetcode-review 根据这次会话整理错题复盘，先不要保存。
```

普通匹配由模型决定是否调用 `skill`。`/name` 由后端识别本轮用户输入，直接把正文加入本轮上下文，不要求模型先调用工具。它只识别真实用户首个文本块中的独立 `/name`，历史消息、题目资料和工具结果不触发。

聊天中的「加载 Skill」「读取 Skill 参考资料」复用工具卡片，可展开查看参数和返回内容。显式 `/name` 注入属于上下文事件，不产生工具卡。

## 左侧 Skill 库

最左侧活动栏的卷轴图标打开 Skill 库，覆盖原题目列表位置，保持分栏宽度。按「本地」「内置」分组，支持名称和描述搜索、分组折叠以及手动刷新。本地与内置同名时仍只显示优先的本地版本。

列表只获取元数据；点击条目后读取完整正文，用 Markdown 在同一侧栏展示。可查看来源和调用限制。点击「在对话中使用」会打开右侧对话，将 `/名称` 加到现有草稿前并聚焦输入框，不自动发送。禁止显式调用或已停用的 Skill 仍可查看，使用按钮禁用。

列表与详情均支持启用、停用；停用清单保存在 Skill 根目录的 `.library-state.json`，重启后保留。停用名称不会出现在模型目录中，`skill`、`/名称` 和资源读取都不能重新加载它；已写入历史会话的内容不删除。本地与内置同名时停用整个名称，避免静默回落到内置版本。

本地 Skill 支持确认删除，将已发现的目录包或平铺文件原子移动到同一根目录的 `.trash/` 回收区，不递归删除或跟随包内链接；内置 Skill 只支持停用和启用。删除前先停用，防止删除期间或同名条目回落后重新加载。删除与 `write_skill` 共享写入锁，写入中需稍后重试；回收区和状态文件不参与 Skill 发现。

模型通过 `write_skill` 保存后，打开的库会自动刷新；应用重新聚焦和可见时的定期刷新也会发现本地手动变更。返回列表保留本次搜索条件。创建和修改正文仍通过已有工具及审批链路完成。

新增链路：`SkillLibrary → useSkillLibrary → preload skills IPC → Electron skill-library → DesktopChatServer → SkillLibraryController → SkillRegistry`。HTTP 提供 `POST /api/chat/skills/list`、`/get`、`/enable`、`/disable`、`/remove`，管理动作仅接收准确名称，使用现有本机令牌认证。领域层维护可用性，`ISkillStateStore → FileSkillStateStore` 保存启停状态，文件来源负责受限删除。Skill 预览不追加模型上下文或会话日志，点击使用后真正发送消息时才按原有 `/name` 规则加载。

## 通过对话创建和修改

后端已注册 `write_skill`，可直接要求：

```text
创建一个 boundary-review Skill，用于检查算法代码的边界条件。
包含空输入、重复元素和整数溢出的参考清单，保存到本地，之后加载验证。
```

模型先用 `get` 读取目标文件，获得原文和 `version`，再用 `save` 提交完整内容和 `baseVersion`。新文件版本为 `missing`，已有文件版本为原始 UTF-8 字节的 SHA-256。默认每次保存会出现审批卡，可以展开检查完整参数，点击「允许本次」后才写盘。`get` 不审批；拒绝或在审批期间停止对话不写入。

例如，读取主文件：

```json
{"action":"get","name":"boundary-review","path":"SKILL.md"}
```

创建时保存完整文件：

```json
{
  "action":"save",
  "name":"boundary-review",
  "path":"SKILL.md",
  "baseVersion":"missing",
  "content":"---\nname: boundary-review\ndescription: 检查算法代码的边界条件\n---\n# 边界检查\n先确认空输入、重复元素与溢出，再给出反例。"
}
```

修改时必须先 `get`，将返回的真实 `version` 作为 `baseVersion`。版本变化时返回 `SKILL_VERSION_CONFLICT`，保留当前文件，需重新读取并核对差异，不能强制覆盖。重复提交同一个旧版本同样被拒绝，避免盲目重试。未能确认提交结果时先 `get` 核实。

主文件先保存，参考文件再逐个保存，每次都先读取目标版本。只允许 `skills/<name>/` 下的标准目录包；写入时 YAML `name` 必须与目录名一致，主文件必须准确为 `SKILL.md`，正文不能为空。参考文件名使用字母、数字、下划线、短横线和点，嵌套目录用 `/`。拒绝绝对路径、越界、链接、junction 和系统保留文件名。

该工具支持创建及修改文本，暂不提供删除或迁移旧布局。已有平铺文件或其他目录中的同名 Skill 返回布局冲突，需先手动整理，避免悄悄创建一个优先级不明的副本。内置 Skill 不被改写；创建同名本地包后遵循已有本地优先规则。

保存采用短时间跨进程锁和同目录临时文件原子替换，单文件为一次提交。多个文件分别审批、保存，不构成整包事务；中途停止时已保存文件保留。新内容在下一次模型请求发现，Skill 正文需重新加载。文件结果保留在会话工具事件中，重启不会重放历史写入。设置 `GODE_AGENT_WRITE_APPROVAL=false` 会按已有全局配置跳过写入审批。

## 自定义文件

Windows 默认目录：`D:/Gode Harness/skills`。应用启动时创建目录；不会自动在其中复制内置 Skill。

```text
D:/Gode Harness/skills/
├─ my-review/
│  ├─ SKILL.md
│  └─ references/
│     └─ checklist.md
└─ quick-hint.md
```

`my-review/SKILL.md` 保存为 UTF-8：

```markdown
---
name: my-review
description: 检查算法代码的边界条件，适用于用户请求代码检查时。
user-invocable: true
disable-model-invocation: false
---
# 边界条件检查

1. 先了解题意及用户当前代码，不猜测缺失代码。
2. 需要详细清单时，用 read_skill_resource 读取 references/checklist.md。
3. 给出最小反例，解释原因；没有实际运行时不得声称测试通过。
4. 未经用户要求不要保存笔记或修改错题本。
```

`references/checklist.md` 是普通 UTF-8 文本，例如：

```markdown
# 检查清单
- 空输入、单元素、重复元素。
- 整数溢出、下标边界。
- 时间和空间复杂度。
```

然后发送 `/my-review 检查当前代码`，或让模型按任务匹配。模型工具参数分别为：

```json
{"name":"my-review"}
```

```json
{"name":"my-review","path":"references/checklist.md"}
```

名称须为小写字母、数字及分隔用的短横线，最多 64 字符；`name`、`description` 必填。支持可选 `whenToUse` 补充使用时机。根目录只发现顶层目录包及平铺 `.md`，不递归搜寻。平铺文件是独立 Skill，不能读取同目录其他文件作为资源。同一本地来源内重名时按路径排序保留第一项；本地与内置同名时以本地为准，包括调用限制。

每次模型请求重新发现元数据，加载时重新读正文。增删改文件后下一次模型请求生效，无需重启；已进入会话的旧内容仍作为历史保留，新正文需重新加载。

| YAML 字段 | 默认 | 作用 |
| --- | --- | --- |
| `disable-model-invocation` | `false` | `true` 时不进入模型目录，禁止模型自主加载 |
| `user-invocable` | `true` | `false` 时不接受 `/name` 显式注入 |

两者独立：`disable-model-invocation: true` 配合 `user-invocable: true` 表示仅接受显式调用，其参考资源仅允许在显式调用的当前轮读取。两者均禁用时无法调用。无效 YAML 或元数据会被跳过，IDEA 控制台显示原因。

## 配置

在 IDEA 的 Application 环境变量中按需设置，未设置时使用默认值：

```dotenv
GODE_SKILL_ROOT=D:/Gode Harness/skills
GODE_SKILL_MAX_ENTRIES=128
GODE_SKILL_MAX_FILE_BYTES=262144
```

根目录跟随 `GODE_DATA_DIR`；显式 `GODE_SKILL_ROOT` 优先。目录上限范围 `1..1024`，来源扫描和最终合并目录均受限。单文件字节上限范围 `1024..4194304`，默认 256 KiB；发现阶段只解析 YAML 头，正文超过上限时仍可被发现，但加载会失败。YAML 头上限 64 KiB。目录中的描述最多向模型展示 500 字符。

正文及资源工具结果继续经过现有结果大小策略：大结果可能转为预览及附件，模型按返回的恢复信息继续读取，参见[结果大小管理](tool-result-size.md)。Skill 本身不绕过上下文压缩。

## 流程与持久化

```text
Application / DesktopBackendConfiguration
  → SkillPlugin 注册来源、工具和 beforeModel 回调
  → ReactLoopAgent.callModel
      → ModelContextRegistry → SkillContextContributor
          → SkillRegistry → 来源仅读取 YAML 元数据
          → 目录变化或被压缩隐藏时写入 skill-catalog 上下文
          → /name 可选注入正文
      → 原有裁剪、压缩和模型请求
  → 模型返回 skill(name)
      → DefaultToolRuntime → LoadSkillTool → 来源读取正文
      → 工具结果写入 SessionLog，再进入下一次模型请求
  → 模型按需调用 read_skill_resource(name, path)
```

目录和显式正文采用已有 `UserMessage` 事件，来源分别为 `Context("skill-catalog")`、`Context("skill-invocation:<name>")`；模型加载正文和参考资料使用普通工具调用及结果事件，不新增日志事件类型。都随现有 `sessions/<id>/session.jsonl` 持久化，重启恢复。可见目录未变化时不重复追加；压缩隐藏目录后会在下一次请求前重新提供当前目录，正文按普通消息参与压缩。

插件停止时撤销来源、工具与模型前置回调，历史内容保留。新增的 `beforeModel` 是通用模型请求上下文扩展点，Loop 不包含 Skill 专用分支。

## DDD 文件位置

以下 Java 路径均位于 `com/gode` 下：

| 层 | 目录 / 文件 | 职责 |
| --- | --- | --- |
| domain | `domain/agent/model/valobj/skill/` | 元数据、正文、发现结果 |
| domain | `domain/agent/adapter/port/ISkillProvider.java` | 来源接口 |
| domain | `domain/agent/adapter/port/ISkillFileStore.java` | 版本化本地文件读写接口 |
| domain | `domain/agent/service/runtime/skill/` | 合并目录、注入上下文、加载和资源工具 |
| domain | `domain/agent/service/runtime/skill/WriteSkillTool.java` | 模型写入工具及参数校验 |
| domain | `domain/agent/service/runtime/context/ModelContextRegistry.java` | 通用模型前置回调 |
| domain | `domain/agent/service/runtime/plugin/builtin/SkillPlugin.java` | 注册与生命周期清理 |
| infrastructure | `infrastructure/adapter/skill/` | 本地文件、classpath 来源与安全 YAML 解析 |
| infrastructure | `infrastructure/adapter/skill/FileSkillFileStore.java` | 字节版本比较、路径限制、进程锁和原子替换 |
| app | `desktop/SkillSettings.java`、`DesktopBackendConfiguration.java` | 配置和装配 |
| app resources | `agent/skills/` | 两个内置 Skill 及参考资料 |
| trigger | `trigger/http/SkillLibraryController.java` | 桌面 Skill 目录及正文只读接口 |

内置来源直接通过 classloader 读取，IDEA 和 JAR 均可使用，无需解压 Skill。

资源只能读取当前目录包内的 UTF-8 文本，拒绝越界、绝对路径及链接逃逸；脚本也仅返回文本，不执行。此版没有远程下载、文件监视器或多 Agent 独立 Skill 作用域。

## 验证

隔离目录中的 40 项 Java 检查覆盖元数据发现、按需读取、调用限制、热更新、路径越界、Windows junction、日志重启恢复、JAR 读取和插件清理。真实 Java + Electron + 本地假模型验证按需正文及资源、显式调用、动态新增及修改、工具卡和后端重启恢复；不调用用户模型、不修改用户数据。已有审批、拦截、并行、超时和结果大小检查同步通过。

另有 68 项写入检查覆盖创建、更新、手动编辑冲突、资源读取、字节预算、无效 YAML、取消、进程锁、目录限制、真实 Windows junction，以及实际运行层中的允许、拒绝、取消和插件停用。
桌面写入链路以真实 Java、Electron 和本地假模型验证：审批前文件不存在、允许后保存、参考文件单独审批、同轮自动发现与加载、版本化修改、拒绝与停止不创建文件、后端重启恢复、生成 Skill 的 `/name` 调用，以及中文工具卡。
