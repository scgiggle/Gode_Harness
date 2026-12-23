# Gode Harness 算法工作台

独立桌面应用：`gode-workbench/`。使用 Electron + React + Monaco，视觉参考 DSH 的对话工作区及 VS Code 的资源管理器、标签栏、编辑器和状态栏；代码独立实现。

编辑器支持通过对话读取代码、提出修改并在 Monaco Diff 中接受或拒绝，见[编辑器工具与 Diff 确认](editor-tools.md)。

## 启动

需要 Node.js 22.12+ 或 24+、JDK 17+ 和 Maven。在项目根目录打开 PowerShell 执行：

```powershell
cd gode-workbench
npm install
npm run dev
```

`npm run dev` 会直接打开独立桌面窗口，支持拖动标题栏、最小化、最大化和关闭。开发服务仅在后台监听本机，自动选择空闲端口，关闭桌面窗口后会一并停止。已有网页预览占用 5173 端口也不影响桌面启动。

后端独立运行：在 IDEA 中启动 `com.gode.Application`，同时提供题库（默认 `8092`）和聊天（默认 `8093`）。模型地址、Key 和模型名称在桌面设置中填写，详见[模型设置](model-settings.md)。`npm run dev` 只启动 Vite 和桌面窗口，不编译、启动或关闭 Java 进程。

首次连接空题库自动同步目录，以后直接读取 H2 缓存。Java 源码更新后重启 IDEA 后端；Electron 主进程或 preload 更新后重启桌面。浏览器预览可在后端启动后运行 `npm run dev:web`；修改题库端口时浏览器预览的代理也需设置相同端口。

首次启动需下载 Electron。普通浏览器开发预览仍可用 `npm run dev:web`，它不是默认入口。

```powershell
npm start
```

`npm start` 构建前端后启动桌面应用，不依赖 Vite 开发服务。开发与打包版本都使用固定的 `gode://workbench` 本地协议加载页面，Monaco Worker 也从应用中加载，不依赖 CDN。

`npm start` 和发行版同样连接独立运行的后端，本次未重新打包。

## Java Loop 对话配置

无需模型环境变量。启动后在左下角「工作台设置 → 模型连接」填写 API 地址、API Key，获取可用模型或手动填模型名，测试连接并保存。下一轮对话立即使用新模型，已有会话历史保留。未保存前的测试和获取模型不改变运行配置。

设置保存到 `D:/Gode Harness/config/model.json`，重启恢复；Key 与力扣 Cookie 无关。页面不读取已保存的 Key，留空沿用，更换地址需重新填写。旧环境变量仅在尚未保存本机配置时作为默认来源。高级设置支持输出上限、上下文窗口、自动压缩等参数，见[模型设置](model-settings.md)。

对话路径是 `ChatPanel → useLoopChat → preload IPC → Electron loop-chat → DesktopChatServer → ReactLoopAgent → 模型/工具`。Java 将普通文本增量、已提交的助手消息、工具执行状态和终结原因通过 NDJSON 发回 Electron，再按 requestId 转发到当前聊天。摘要生成不进入正常回复的实时流。底层模型仍使用原有的 Chat Completions 流适配器。

会话独立于题目，一个会话可讨论多道题。切题保留 session 和聊天记录，下次发送时附带当前题目的正文、示例和约束；勾选「附带代码」时加入当前语言的代码。点击「新对话」才创建新的 session（首次没有会话时自动创建）。页面只在 `gode.workbench.loop-session.active` 保存当前会话 ID，消息历史从 `D:/Gode Harness/sessions/<sessionId>/session.jsonl` 恢复，`GODE_DATA_DIR` 可统一修改数据根目录，`GODE_SESSION_ROOT` 可单独覆盖会话目录。恢复界面不把摘要显示为用户输入。

标题栏的历史图标在聊天面板内展开下拉列表，按最近更新时间展示会话标题和相对时间，支持搜索、方向键选择、Enter 打开，Esc 或点击外部收起。点击一项可恢复并继续对话。列表从 Java 持久日志分页读取，每页 50 项，搜索时逐步读取更早的页面，不依赖旧前端的会话索引，不修改日志或取得写锁。正在回复时可浏览，回复结束或停止后可切换。重启继续上次选中的会话。首次升级优先沿用当前题目原有的会话，其余旧会话也能在历史中找到。没有会话消息时保持空白，不显示预置聊天。

停止操作通过独立请求取消实际模型调用，已生成并成功写盘的部分回复保留。切换题目不取消当前回复；收起或卸载聊天面板会发起取消，关闭应用后的中断记录由原有恢复逻辑处理。当前为个人桌面入口，同一服务同时只执行一轮，运行中不能追加消息；尚未实现信箱。模型工具为 `echo`、`uppercase`、`workbench_plugin`；当前没有 MCP 适配，编辑器运行和提交由 Electron 直接请求力扣。

聊天服务只监听回环地址，不开放浏览器跨域访问。后端启动后生成随机桥接令牌，将端口和令牌写入 `D:/Gode Harness/backend-connection.json`。Electron 主进程自动读取，页面拿不到令牌，模型 Key 不写入连接文件。后端正常停止时撤销连接信息，重启后桌面请求自动读取新配置。

Spring 通过 `DesktopBackendConfiguration` 管理聊天、题库、插件、日志和线程池的生命周期。`DesktopChatServer` 提供 HTTP/NDJSON 接口。Java 统一从 `Application` 启动，桌面脚本不启动后端；后端只包含当前 Harness 四个模块。

历史列表每行右侧提供删除按钮（悬停或键盘聚焦时显示），在列表内确认后删除该会话的 `session.jsonl`，同时清除服务端缓存。删除当前会话会清空聊天并创建新会话，删除其他会话不影响当前聊天。运行中的会话需先停止回复；损坏的历史也可删除。空的 `session.lock` 文件保留，以保持跨进程锁的一致性。删除仅针对聊天日志，不修改题库、登录信息、代码或笔记。

通过对话创建并安装界面小组件、面板，参见 [界面插件说明与 DDD 目录](plugins.md)。最左侧「插件库」在原题目列表区域展示已安装插件，支持搜索、启用、停用和确认删除，切换时保持分栏宽度。聊天标题栏的拼图图标保留快捷管理入口。

插件还可显示在中间独立标签页（`editor.tab`）和应用内悬浮窗口（`workbench.floating`）。新安装后自动打开，关闭后可从插件库重新打开；悬浮窗口支持拖动和缩放。标签切换保留代码与插件内容，关闭页面执行插件清理，窗口位置、尺寸与视图开关保存在本机。

最左侧卷轴图标打开 [Skill 库](skills.md)，在原左侧栏按本地和内置分组显示，支持搜索和查看 Markdown 正文。点击「在对话中使用」将 `/名称` 填入聊天草稿，保留已有输入，由用户发送；模型生成的本地 Skill 保存后自动刷新。此功能涉及 Electron 主进程和 preload，升级后需重启桌面及 IDEA 后端，无需打包。

## Windows 打包

```powershell
npm run desktop:dist
```

在 `release/` 下生成 Windows x64 便携版 `Gode-Harness-0.1.0-x64.exe`，双击即可运行，不需要 Node.js、浏览器或前端开发服务。此版本尚未配置代码签名或自动更新。

只生成解包目录用于检查：

```powershell
npm run desktop:pack
```

解包目录中的 `release\win-unpacked\Gode Harness.exe` 也可以直接运行，但需要保留旁边的资源文件，不能只复制这一个文件。打包临时文件写入项目的 `node_modules/.cache/desktop-build`，不会把大体积压缩文件写入系统盘临时目录。

Windows 桌面应用数据目录默认为 `D:/Gode Harness`，可通过 `GODE_DATA_DIR` 修改。代码、笔记、收藏、会话 ID 等 localStorage 数据位于其 `Session` 子目录，由 Electron 的持久化会话管理；关闭、重启或替换程序后保留。Java 聊天历史保存在同一数据根目录的 `sessions` 子目录。网页预览与桌面版的数据相互独立，未自动迁移。开发版与发行版共享本机桌面数据；同一数据目录仅允许一个实例，再次启动会唤醒现有窗口。

## 页面能力

- 左侧初始显示题目列表，分类可展开、收起，支持题号、中文、英文和标签搜索，以及难度、收藏、已掌握筛选。点击题目后，左侧切换为题目描述、完整示例、约束和个人笔记；可返回列表或切换上一题、下一题，返回列表保留搜索和筛选状态。
- 中间专注代码编辑与测试、运行区域，使用 Monaco 编辑器，支持 Java、Python 和 JavaScript；题目详情不再占用编辑器上方空间。
- 代码按题号、语言独立保存；可下载、重置。笔记、收藏、完成状态、当前会话 ID、主题与字号保存在桌面应用自己的持久化 localStorage 中。网页预览则保存在相应浏览器。
- 题目面板与聊天面板支持鼠标拖动分隔线调整宽度，或聚焦分隔线后用左右方向键调整；列表与详情共用同一宽度，点击题目、返回列表时各分栏大小保持不变。窄屏面板使用抽屉布局。
- 各面板采用独立细边框与 10px 圆角，左右分栏及代码区、测试区之间留出 8px 间隔；间隔中间的小圆点提示可拖动，悬停或键盘聚焦时显示强调色拖动线。
- 在 Light Modern 配色基础上增强对比度：深色正文和辅助文字、中性灰外框与浅灰侧栏、白色编辑区，选中题目使用浅蓝底与深蓝文字；边框、输入框轮廓、行号和滚动条也加深。浅色与深色主题保持相同布局和字号。
- 默认浅色主题参考 VS Code 官方 [Light Modern](https://github.com/microsoft/vscode/blob/main/extensions/theme-defaults/themes/light_modern.json)：中性灰面板、白色编辑区、蓝色强调色，代码高亮参考其继承的 Light+ 颜色。正文 12px、题目列表 11px、代码默认 12px，默认代码行高 21px；底部测试面板和运行按钮保留原来的字号。主题和编辑器字号可在设置中调整，代码字号提供 12–20px 的选项。旧版默认代码字号 13–15px 会一次性调整为 12px，后续手动选择仍会保留。后续查看源码修改使用 `npm run dev`，无需打包。
- 对话通过 Java Loop 请求配置的模型服务，支持实时文本、工具状态、附带代码、快捷提问、实际取消、新对话和复制。完整消息以会话日志为准，重新打开时恢复。
- 打开或切换会话时直接定位到最新消息。停在底部时跟随生成内容；向上滚动或拖动滚动条离开底部后保持阅读位置，手动滚回底部即恢复跟随。工具卡片高度及面板尺寸变化沿用同一规则。
- 页面精简重复标题、欢迎介绍与常驻操作说明；聊天区使用简短的快捷提问，标识为 Loop，操作说明放在悬停提示和帮助中。题目正文、示例与约束保持完整。
- 页面文字提示由统一的 Tooltip 组件展示，使用 8px 圆角、主题背景和轻阴影，支持鼠标悬停、键盘聚焦、窗口边缘避让及弹窗内显示；替代无法自定义样式的原生 `title` 提示。
- 题库来自力扣中国站公开目录，包含中文、英文、难度、标签、付费标记和非纯数字题号；验证时共 4489 条，实际数量以同步结果为准。目录按 100 条分页同步，完整成功后才原子替换本地快照；网络、分页、数据库写入失败会保留旧目录。
- 全量目录在客户端搜索和筛选，分类树使用虚拟滚动，只渲染可见行。每题仅归入一个主要分类，完整知识点标签仍可搜索。快捷搜索一次显示最多 80 项，更多结果通过关键词缩小范围。
- 点击题目时获取正文、真实代码模板和示例；详情缓存 7 天，再次打开优先使用缓存。正文经过 HTML 清理后展示；付费题保留目录和权限说明，不提供账号权限绕过功能。部分数据库/Shell 题没有 Java、Python 或 JavaScript 模板，对应编辑器显示只读说明；无法结构化提取的示例仍保留在完整正文中。
- 题库只展示后端返回的真实目录；没有数据或服务未连接时显示空状态与连接提示，不预置示例题、代码模板、用例或完成进度。没有当前题目时，编辑器和测试区域为空，聊天不附带题目上下文。原数字题号的真实代码、笔记、收藏和完成状态沿用原存储键。
- 测试面板展示示例输入与预期输出，本地不执行代码。「测试用例」内用例切换行右侧的空心三角运行当前选中的官方用例，显示在「测试结果」并标明用例编号；代码区上方的向上箭头用于真实提交，判题结果在「提交结果」中展示。
- 聊天快捷提问采用无边框图标文字样式，常驻输入框上方；当前题目以紧凑卡片展示，包含浅色题目图标、加重标题与题号标签，支持长标题省略及悬停查看。
- 拖动代码区与测试面板之间的横向分隔线可调整底部面板高度；向上拖动放大，向下拖动缩小，也可聚焦分隔线后用上下方向键调整。测试用例、运行结果、提交结果与日志共用高度，收起再展开时保留；窗口缩小时自动限制高度，为代码编辑区保留空间。
- 当前使用 Electron 桌面和独立 Java Loop，不包含旧浏览器扩展及 ADK 链路。

## 力扣账号与个人状态

左下角账号图标 →「登录力扣」，在独立的力扣中国站官方窗口完成验证码或密码登录。登录成功后关闭登录窗口并自动同步做题状态；账号面板显示用户名、已通过/已尝试数量、上次同步时间，并提供手动同步和退出操作。遇到官方安全验证时需在窗口中手动完成；第三方 OAuth 弹窗暂不支持。

登录窗口打开期间，没有登录 Cookie 时只读取本地状态，不持续请求账号接口。主进程在登录 Cookie 变化、页面加载完成和登录窗口关闭后检查会话；账号请求失败时逐步延长间隔，最多自动尝试 5 次，再提示手动检查。已有会话在启动时检查失败也会重试。检测不依赖主窗口是否处于前台，账号与同步进度通过受限 IPC 主动通知工作台；状态版本号防止较早的响应覆盖新结果。窗口未自动关闭时，可回到账号面板点击「检查登录状态」。登录窗口保留 Electron 默认浏览器标识。Cloudflare 对内嵌浏览器的兼容性有限，实际真人验证仍需手动完成。

官方窗口仍打开时，账号确认优先通过该窗口向同源 `/graphql/` 请求 `userStatus`，由浏览器自动携带登录 Cookie；只有查询结果返回给主进程，登录 Cookie 不通过页面脚本导出。页面查询不可用时回退到同一持久化会话请求。页面正常跳转导致的 `ERR_ABORTED` 不作为登录失败，后续页面成功加载会清除旧的导航错误。终端中 `[leetcode-account]` 开头的日志用于区分会话存在、账号查询、同步请求和网络错误，不输出 Cookie 值、密码或用户名。

Chromium 会把 Cookie 覆盖通知为「移除旧值（overwrite）→ 添加新值」。相同会话值的续期根据内存指纹去重，请求期间的服务器令牌刷新不会作废正在处理的账号响应或取消状态同步。实际移除登录 Cookie 和主动退出仍清除账号状态；空闲时变更会话仍重新确认账号。指纹只用于识别重复事件，不用于认定登录成功，账号必须经官方接口确认。

题库列表增加「已通过」「已尝试」筛选，题目详情显示相应的力扣状态。官方状态与原来的本地「已掌握」、代码、笔记、收藏分开保存；本地标记不会被同步覆盖，也不会上传力扣。切换账号请先退出，再登录另一个账号。

登录态由 Electron 独立的持久化会话 `persist:leetcode-account` 管理，Windows 默认位于 `D:/Gode Harness/Session/Partitions/leetcode-account`。Cookie 不传给 React 页面或 Java 题库服务，不写入项目配置、日志或个人状态 JSON。账号状态快照位于 `D:/Gode Harness/leetcode-progress/`，文件名按用户标识散列；只有验证当前账号后才会读取该账号的快照。退出清理登录会话，不删除本地练习数据和各账号的状态缓存。

账号面板分为「快速同步」与「完整同步」。首次没有完整快照时自动完整同步；已有快照时，启动或重新登录后自动快速同步一次，也可手动点击「快速同步」。快速同步通过 Electron 登录会话分页访问 `/api/submissions/`，只检查自上次检查点以来的提交；不重新扫描全部题目。全站提交列表缺少题目标识时，先以官方原名/译名精确匹配本机题库，保留全部同名候选。唯一匹配可直接合并提交状态；重名题不猜测具体提交归属，而是按最多 20 个候选一批查询 `question { titleSlug status }`，仅合并这些候选的官方已通过/已尝试状态。无记录的候选不会被误记为失败。状态按本次同步缓存，跨页不重复查询；请求沿用节流、账号绑定和取消信号。此路径不使用访问额度较严的 `submissionDetail`，不下载代码，也不逐条补查提交详情。全部确认后才写入进度和新检查点，失败仍保留旧快照。已通过状态不会被失败提交降级，应用内正式提交仍即时更新题目状态。

GraphQL 可能返回 HTTP 200，同时在 `errors` 中报告“超出访问限制”。此类响应按限流处理，暂停后续请求并遵循冷却时间，不显示为普通的“返回不完整”。快速同步的新题目核对路径不使用提交详情接口。

快速同步向前重叠读取五分钟，兼容同秒提交和同步过程中的新记录。最多读取 10 页、每页请求 100 条；到达旧记录边界或历史末尾后，再确认账号并一起保存进度与检查点。旧版快照首次使用时向前重叠半小时。判题中、请求中断或落盘失败时保留原快照和检查点；记录过多、格式异常时明确提示使用「完整同步」校准，不把不完整的快速扫描当作完成。

完整同步通过 GraphQL 分页读取全部 `titleSlug` 和 `status`，最后再次验证账号后写入快照；保留独立的完整同步时间。两种同步的分页请求都至少间隔 3 秒；约 4500 道题目的完整状态同步需要两分钟左右，具体取决于网络。退出或实际移除登录会话会取消进行中的同步。该能力仅在桌面版可用，浏览器预览会提示使用桌面应用。

每页读取成功后，将断点单独保存到账号快照目录中的 `<账号散列>.pending.json`，包含所属账号、开始时间、题目总数、已读题目标识及状态，不包含 Cookie。断点有效期为 30 分钟，重新验证同一账号后可以续读；题目总数发生变化时废弃旧断点并提示重新同步。完整结果仍单独保存为 `.json`，未完成的部分不会显示为已完成同步，也不会覆盖上次完整结果。

遇到 HTTP 403 或 429 会暂停同步，至少冷却 60 秒，并遵循响应中更长的 `Retry-After`。账号面板显示暂停时间，冷却结束后可点击「继续同步」。如果官方要求安全验证，点击「验证登录」在官方窗口完成验证，再继续同步；不会自动重试安全挑战。断点也能跨应用重启恢复；如所有页面已读完，仅最后的账号确认失败，重试会直接进行最后确认。降低请求频率不能保证消除官方接口的访问限制。

账号连接用于状态同步、下述代码提交和个人笔记读写；收藏仍只保存在本地。力扣网页接口可能变化；真实账号登录仍需用户完成验证。

## 运行、提交与判题

重启桌面 `npm run dev` 后，先登录力扣，再点击编辑器上方的「提交到力扣」箭头。
此操作会产生真实提交记录。提交链路直接使用 Electron 的账号会话，不经过 Java，也不向页面导出 Cookie。

用例切换行右侧的三角按钮或 `Ctrl+Enter` 运行当前选中的用例。主进程按编号读取力扣 `exampleTestcaseList` 的原始输入，而非解析页面显示的文字；缺少所选用例时明确报错，避免静默运行用例 1。仅旧接口缺少列表时，用例 1 可回退到 `sampleTestCase`。使用
`POST /problems/<slug>/interpret_solution/`，取得 `interpret_id` 后查询结果。
只运行示例，不产生正式提交记录，也不更新账号的「已通过」状态。当前界面未提供自定义输入编辑。
运行与提交按题目分别保存结果，共用防重入控制；发送代码后切换语言或修改代码不影响已发出的请求。
运行接口返回执行成功但比较结果存在错误时显示「答案错误」；没有比较信息时只显示「运行完成」。

```text
App → useLeetcodeSubmission → preload IPC → main → leetcode-account
    → leetcode-submissions → 力扣查询内部 questionId → submit → submissionId
    → 每 1.5 秒 check → 提交结果面板

同一入口 action=run → interpret_solution → interpret_id → check → 运行结果面板
```

支持 Java、Python 3、JavaScript。题号可能与内部 ID 不同，因此先按 slug 查询 `questionId`
及允许的语言。显示通过、答案错误、编译错误、运行错误、超时等状态，以及接口返回的耗时、
内存、通过用例数和错误详情。错误文本按普通文本显示，不作为 HTML 执行。

正式提交通过后，先展示判题结果，再单独查询性能统计，不阻塞下一次运行或提交。
沿用登录会话，通过 GraphQL `submissionDetail` 读取 `runtimePercentile`、`memoryPercentile`，
并查询 `/submissions/api/runtime_distribution/<id>/` 与
`/submissions/api/memory_distribution/<id>/`。结果面板可切换耗时、内存分布，悬停或键盘聚焦
柱条查看区间占比；虚线标出本次提交的位置。内存分布按接口的 KB 数值换算为 MB。
统计缺失时保留已取得的数据与判题结果，点击「刷新统计」仅重新查询统计，不提交代码。
统计只用于本次登录账号、本次打开期间已经判定通过的正式提交，示例运行不查询统计。
完整统计按提交编号缓存；缺失字段显示暂无数据，不根据分布自行推算击败比例。

提交期间防止重复点击。查询两分钟后仍未结束、网络失败或被限流时保留提交编号，使用
「继续查询」只查询原记录，不重新提交。提交 POST 没有可确认的响应时提示先去力扣记录核对，
不会自动重发。登录过期或 403 验证要求会提示重新连接，429 会暂时暂停请求。

提交及查询期间的同账号 Cookie 轮换不会清空账号或结果面板。检测到轮换后先重新确认账号，
确认同一账号才继续下一步；真实退出仍会取消请求，切换账号会阻止继续提交或展示旧账号结果。
桌面接口缺失时会在「提交结果」显示完整重启提示，而不是只短暂显示消息。
Electron 主进程及 preload 更新后需要关闭桌面窗口，并在启动终端停止旧开发进程后重新
执行 `npm run dev`；仅网页刷新或 Vite 热更新不足以加载新主进程。
终端 `[leetcode-submission]` 日志记录验证阶段及各接口 HTTP 状态，不输出 Cookie 或提交源码。
插件轮询的后端离线错误经 IPC 返回页面展示，不再反复在主进程打印相同堆栈；账号运行和提交不依赖该插件连接。

切换题目不停止当前查询，每道题分别显示上次结果；退出账号会清空当前结果视图。
结果和待查编号只在本次打开期间保留，关闭后应从力扣提交记录查看，不自动续查或重提。
正式判题后更新该账号的本地做题状态，后续失败不会覆盖已经通过的状态；已有完整进度快照时
回写缓存，首次完整同步进行中时合并到同步结果。此流程不会修改本地「已掌握」标记。

已用隔离 Electron 和模拟力扣接口验证示例运行、判题状态、查询重试、切题及账号隔离；未代替用户向真实账号运行或提交代码。

## 快捷键

| 快捷键 | 功能 |
| --- | --- |
| Ctrl/Cmd + K | 搜索并切换题目 |
| Ctrl/Cmd + S | 保存当前代码 |
| Ctrl/Cmd + B | 显示或隐藏题目面板 |
| Ctrl/Cmd + J | 显示或隐藏测试面板 |
| Ctrl/Cmd + Enter | 运行当前选中的测试用例并显示结果 |
| Enter / Shift + Enter | 发送提问 / 输入换行 |

## 文件分工

```text
gode-workbench/
├─ package.json
├─ vite.config.ts
├─ index.html
├─ electron/
│  ├─ main.cjs                     # 桌面主进程、窗口、本地协议、外部链接
│  ├─ leetcode-account.cjs         # 官方登录窗口、独立会话、状态同步与账号缓存
│  ├─ leetcode-submissions.cjs     # 内部题目 ID、示例运行、代码提交、判题查询与结果转换
│  ├─ leetcode-submission-statistics.cjs # 提交性能查询定义、百分比校验与分布数据转换
│  ├─ backend-connection.cjs       # 主进程读取本机后端连接信息
│  ├─ loop-chat.cjs                # Java 聊天请求、NDJSON 流转发与取消
│  └─ preload.cjs                  # 桌面识别、主题与受限的题库/账号接口
├─ scripts/dev-desktop.mjs         # 只启动 Vite 和桌面窗口，后端由 IDEA 启动
├─ scripts/start-desktop.mjs       # 启动已构建的桌面应用
├─ scripts/build-desktop.mjs       # Windows 打包，复用 Electron，临时文件留在项目盘
├─ desktop-assets/                # Windows 应用图标
├─ public/favicon.svg
└─ src/
   ├─ App.tsx                       # 工作台布局、面板状态与页面操作
   ├─ styles.css                    # 深浅主题与响应式布局
   ├─ data/problems.ts              # 题目类型、语言名称与文件名
   ├─ lib/storage.ts               # 浏览器存储封装
   ├─ lib/catalog.ts               # 题库请求、分类、HTML 清理及详情转换
   ├─ lib/useProblemCatalog.ts     # 首次同步、进度轮询、目录与详情状态
   ├─ lib/useLeetcodeAccount.ts    # 账号状态、登录检测、自动同步与进度轮询
   ├─ lib/useLeetcodeSubmission.ts # 按题分别保存运行/判题状态、轮询与继续查询
   ├─ lib/useLoopChat.ts           # 当前会话、实时回复、停止与日志恢复
   └─ components/
      ├─ CatalogExplorer.tsx       # 题库树、虚拟滚动、搜索、筛选与同步入口
      ├─ LeetcodeAccountPanel.tsx # 账号、同步状态、登录与退出
      ├─ SubmissionResult.tsx      # 判题结果、耗时、内存与错误详情
      ├─ SubmissionPerformance.tsx # 击败比例、耗时/内存分布与统计刷新
      ├─ ProblemPanel.tsx          # 左侧详情、返回列表、切题、描述与笔记切换
      ├─ ProblemDescription.tsx    # 题目详情与收藏、完成操作
      ├─ CodeEditor.tsx            # Monaco、语言高亮、本地 Worker
      ├─ ChatPanel.tsx             # 跨题 AI 对话、工具状态与提问输入
      ├─ ChatHistory.tsx           # 历史会话分页列表、恢复与切换
      ├─ MarkdownMessage.tsx       # 助手 Markdown 渲染与 HTML 清理
      ├─ ResizeHandle.tsx          # 可拖动与键盘操作的分隔线
      ├─ Tooltip.tsx               # 统一的圆角文字提示框
      └─ Modal.tsx                 # 设置、搜索和说明窗口
```

## 题库存储与后端分工

Windows 默认数据库位于 `D:/Gode Harness/catalog/leetcode.mv.db`，不在前端源码、localStorage 或 JAR 内。`catalog_snapshot` 保存完整目录快照，`catalog_detail` 按 slug 保存正文、模板及缓存时间；同步目录不删除个人练习数据。`GODE_DATA_DIR` 统一设置数据根目录，数据库目录可通过 `GODE_CATALOG_DATA_DIR` 单独覆盖，服务端口可通过 `GODE_CATALOG_PORT` 修改；桌面从后端连接文件自动读取端口。

```text
gode-server/
├─ pom.xml
├─ gode-server-app/src/main/java/com/gode/Application.java
├─ gode-server-domain/src/main/java/com/gode/domain/catalog/
│  ├─ model/CatalogProblem.java          # 目录、详情、快照和同步状态
│  ├─ port/ProblemCatalogSource.java     # 上游题库接口
│  ├─ port/ProblemCatalogStore.java      # 持久化接口
│  └─ service/ProblemCatalogService.java # 分页同步、失败保留、详情请求合并
├─ gode-server-infrastructure/src/main/java/com/gode/infrastructure/adapter/catalog/
│  ├─ LeetcodeCatalogSource.java         # 力扣 GraphQL、超时与有限重试
│  └─ H2ProblemCatalogStore.java         # 本地 H2 持久化
└─ gode-server-app/src/main/java/com/gode/catalog/CatalogServer.java
```

接口：`GET /api/catalog/status`、`POST /api/catalog/sync`、`GET /api/catalog/problems?skip=0&limit=500`、`GET /api/catalog/detail?slug=two-sum`。服务仅绑定回环地址，Electron 通过受限 IPC 调用；浏览器开发预览通过 Vite 代理调用。题库接口不提供 AI 对话、代码执行、判题或提交。

下一阶段可以接入力扣业务工具、MCP，以及隔离的代码执行服务。

## 力扣历史提交

编辑器下方的「提交记录」页签复用当前力扣登录分区，只查询当前题目的提交。每次读取 20 条，点击「加载更多」继续；失败保留已加载列表，重试同一页。详情按需获取代码、耗时、内存及可用的击败比例，可复制代码或打开力扣原记录。已通过提交的详情会独立加载性能分布，点击耗时或内存指标切换柱形图，标记本次提交的位置；统计失败可单独刷新，不重复读取代码或提交。

Electron 的 `leetcode-submission-history.cjs` 通过 `/api/submissions/{slug}/` 读取单题列表，再通过 GraphQL `submissionDetail` 获取详情，并用 `/submissions/api/runtime_distribution/{id}/` 和 `/submissions/api/memory_distribution/{id}/` 获取分布。单题返回未携带 `title_slug` 时使用请求中的题目标识；明确返回其他题目的记录仍拒绝。复用 `leetcode-submissions.cjs` 的请求器、登录校验与限流处理，经已有受限 IPC 暴露 `history`、`history-detail`、`history-statistics`。只有当前账号查询过的提交编号允许请求详情，性能分布仅查询已通过的提交。

历史列表和代码详情暂存在内存，不写入题库数据库或聊天日志。账号退出、切换及面板关闭时清除界面数据；Cookie 始终留在 Electron 主进程。历史接口依赖力扣网站，403、429 或字段变化会显示错误，可验证登录后重试。

## 力扣题解

左侧题目详情增加「题解」页签，每页按力扣默认排序读取 20 篇，显示真实作者头像、官方标记、标题、摘要、题解标签、发布日期与浏览量，可刷新或继续加载。列表卡片区分悬停和选中状态，长标题与摘要自动截断，重复的语言标签去重。点击后在中间独立标签页阅读正文；切回代码保留原编辑状态。题解标签支持关闭，并可通过「查看原文」打开力扣页面。

正文通过 `lib/solutions/markdown.ts` 解析并清理外部 HTML，再由 `components/solutions/` 渲染公式、代码和图片。KaTeX 在本地渲染 `$...$`、`$$...$$`、`\(...\)`、`\[...\]`，代码中的美元符号保持原样。相邻代码块只有带相同力扣解法分组标记（如 `sol1-Java` / `sol1-C++`）时才合并为语言选项卡，默认选择编辑器当前语言，支持键盘切换、语法高亮和复制；不同解法之间保留独立代码组。图片及 GIF 按原顺序展示，支持放大查看和 Escape 关闭，加载失败显示提示。

题解中的力扣视频 UUID 显示为「视频题解」卡片。点击后通过 `videosVideoInfo(fetchType: PLAY_AUTH)` 获取当前会话允许访问的播放授权，再在正文内加载与力扣相同的阿里云播放器。播放器 SDK 在 `gode://leetcode-video` 独立来源的 iframe 中运行，无法调用工作台 IPC；切回代码、插件或其他题解时暂停或销毁播放器。允许的力扣 HTTPS 视频直链使用原生视频控件。视频在线按需播放，不另存视频文件；播放授权不写入题库或聊天日志，也不作为持久缓存。授权缺失、审核未通过、网络或播放失败时显示重试和原文入口，付费或受限视频仍受力扣账号权限约束。

`electron/leetcode-solutions.cjs` 复用 Electron 力扣账号分区，通过 GraphQL `questionSolutionArticles` 和 `solutionArticle` 按需读取，不依赖 Java 后端。公开题解可在未登录状态查询；需要账号或会员权限的内容取决于当前力扣会话。403、429、正文不可用等情况显示错误，提供重试和原文入口，不自动重复请求。

正文下方新增只读评论区。滚动到评论区时通过 `commonTopicComments` 加载 10 条主评论，可切换热门 / 最新、刷新或加载更多；点击某条评论的回复按钮时通过 `commentReplyConnection` 每页读取 5 条回复，收起再展开保留已加载内容。显示作者头像、时间、正文、点赞数、置顶和编辑标记，复用题解的 Markdown、代码、公式和图片渲染；评论中的视频链接回力扣原文。匿名或不可见内容不展示隐藏作者信息。标题旁的评论数来自主评论分页，不包含楼中楼回复，因此可能不同于力扣题解统计的总讨论数。

`electron/leetcode-solution-comments.cjs` 管理评论查询、格式校验和在途请求合并。讨论 ID 必须来自已打开题解的 `topic.id`，不能从题解 URL 中的数字推断；回复 ID 必须属于当前题解已经加载的主评论。评论结果仅保留在当前界面内存，加载失败保留已有内容并提供重试，不自动翻页或循环重试。刷新会重新读取力扣，不使用持久评论缓存。

受限 IPC `leetcode:solutions` 仅接收 `list` / `detail` / `video` / `comments` / `comment-replies` 和已校验的题目标识；详情必须来自已读取的对应题解列表，视频 UUID 必须出现在已打开题解的正文中。列表和少量正文只缓存在内存，退出、切换账号时中止请求并清空缓存。前端由 `useProblemSolutions.ts`、`useSolutionComments.ts`、`ProblemSolutions.tsx`、`SolutionArticle.tsx` 和 `components/solutions/` 负责分页、阅读与媒体展示。Cookie 不返回渲染进程，不写入题库或聊天日志。新增视频或评论功能后需完全退出并重新运行 `npm run dev`，使 Electron 主进程加载新接口；无需重启 Java 后端。

修改 Electron 主进程或 preload 后，需要完全退出开发应用，再在 `gode-workbench` 执行 `npm run dev`；Vite 热更新不会重新加载这些接口。验证命令：`node --test scripts/leetcode-solutions.test.cjs scripts/leetcode-solution-comments.test.cjs scripts/leetcode-submission-history.test.cjs`。

## 力扣个人笔记

Agent 笔记工具与错题本的业务分工、目录、调用链及数据位置见 [学习工具说明](learning-tools.md)。

题目详情的「笔记」页签沿用桌面力扣登录状态，按需读取当前题目的多篇个人笔记，可切换、新建、刷新和加载更多。原有「本地笔记」继续自动保存在本机；点击「保存到力扣」才创建云端笔记，原本地内容保留。选中已有云端笔记后保存会更新该篇；只输入文字不会自动上传。无需修改或启动 Java 笔记接口。

笔记选择使用与历史会话相同的圆角浮层、搜索栏、列表悬停和选中标记，支持长标题省略、键盘选择、Escape 或点击外部关闭；刷新和继续加载位于浮层内，由 `NotesPicker.tsx` 管理。

列表行右侧复用历史会话的悬停垃圾桶按钮和行内二次确认。云端笔记确认后通过 `noteDeleteUserNote` 同步从力扣删除，成功后移除对应本地草稿；删除当前笔记时回到本地笔记，并从第一页重新读取以修正分页。本地笔记按钮只清空本地正文，草稿按钮只删除本地草稿。新笔记入口不删除。删除结果未确认时保留内容和写入保护，先核对再操作，不自动重试。

`electron/leetcode-notes.cjs` 先用 `question(titleSlug)` 解析服务器 `questionId`，再用 `noteOneTargetCommonNote(COMMON_QUESTION)` 分页读取，每页 20 条。新建通过 `noteCreateCommonNote`，更新通过 `noteUpdateUserNote`，删除通过 `noteDeleteUserNote`。Cookie 和 CSRF 只在 Electron 主进程中使用，受限 IPC `leetcode:notes` 接受 `list` / `save` / `delete` / `acknowledge` 和经过校验的账号、题目标识。更新和删除编号必须是当前账号已经从当前题目读取的笔记，已确认删除的相同请求可复用回执并重新核对。

保存前重新验证登录账号；更新前重读云端内容并比较版本摘要，发现其他设备修改会保留本地草稿、显示云端版本，允许使用云端版本或将草稿另存为新笔记。使用云端版本时，原草稿也会作为独立草稿保留。力扣未提供原子的条件更新接口，因此这是一项保存前检查，不能阻止检查之后、写入之前发生的并发修改。

删除也使用当前账号验证、真实题目归属和版本检查；云端版本变化时返回冲突，不发送删除请求。删除不是原子条件操作，仍有检查与实际删除之间的竞态窗口。写入确认记录沿用现有日志，未确认的删除阻止该篇后续保存或删除，直到用户人工核对；不向 Agent 新增删除工具，聊天写审批范围保持原有约定。

`src/lib/useLeetcodeNotes.ts` 管理分页和保存请求，`src/components/ProblemNotes.tsx` 管理选择及编辑。云端笔记的本地草稿以 `gode.workbench.notes.cloud-drafts.v1.<accountSlug>.<problemSlug>` 为键保存在桌面 localStorage，仍位于统一数据根目录的 `Session` 中，不写入 H2 题库或会话日志。账号与题目隔离；切换、刷新、读取失败和重启不会删除草稿。保存期间新增输入不会被成功响应覆盖；未确认结果的保存不自动重试，须先刷新并核对原文，避免重复创建。原来的本地笔记仍使用原存储键，不自动按账号拆分或上传。

完全退出应用后在 `gode-workbench` 执行 `npm run dev`，使主进程加载新 IPC；无需重新打包或重启 Java。验证命令：`node node_modules/typescript/bin/tsc --noEmit`、`node --test scripts/leetcode-notes.test.cjs scripts/leetcode-solutions.test.cjs scripts/leetcode-solution-comments.test.cjs scripts/leetcode-submission-history.test.cjs`。笔记写入通过模拟接口及隔离桌面环境验证，未对真实用户云端笔记进行测试性创建或覆盖。

## 工具执行可视化

聊天中实际调用工具时显示操作、状态和耗时，展开可查看参数与结果，历史从原有会话日志恢复。见 [工具执行卡片](tool-activity.md)。插件的前后执行策略见 [工具执行拦截](tool-interception.md)，被策略阻断时显示“已拦截”。修改后需重新编译并启动 IDEA 中的 `com.gode.Application`。

## 桌面边界

渲染进程使用 `sandbox`、`contextIsolation`，不启用 Node.js 集成。打包版本只从本地应用目录提供静态资源，禁止任意页面导航和弹窗；力扣 HTTPS 链接通过系统默认浏览器打开。原生窗口按钮使用 Windows 自带的标题栏覆盖层，随深浅主题切换。
