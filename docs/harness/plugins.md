# 通过对话创建界面插件

实现 DSH 的「模型编写功能 → 工具安装 → 插槽显示 → 生命周期清理」，适配现有 Java DDD 工程。使用有版本的 UI 插件包，不动态编译 Java，不加载生成的 JAR 或 npm 依赖。

## 使用

在 IDEA 重启 `com.gode.Application`，再重新运行桌面的 `npm run dev`。无需打包。向助手发送：

> 给我创建一个 25 分钟番茄钟，放在聊天输入框上方。支持开始、暂停、重置，重启后恢复计时状态。请实际安装插件。

Agent 安装、启停和删除插件默认需要在聊天审批卡选择「允许本次」；可先展开核对完整参数。插件库里的手动操作沿用原接口，见 [持久任务清单与交互式审批](tasks-and-approval.md)。

然后可以继续要求修改同一个插件、检查运行错误并修复，或启停、卸载。最左侧活动栏的「插件库」拼图按钮会将题目列表切换为已安装插件列表，支持搜索、折叠「已安装」分组；各项右下角齿轮菜单提供启用、停用和确认删除。点击题目图标即可切回，分栏宽度保持不变。插件影响当前个人工作台的所有聊天，不绑定某个 session。

工具安装后返回 `waiting-client`；页面启动成功后上报 `active`，异常上报 `failed` 和错误文本。`active` 表示脚本已启动，功能效果仍需实际操作验证。聊天面板关闭时，`chat.composer` 插件等待面板打开。

## DDD 目录

```text
gode-server/
├─ gode-server-domain/src/main/java/com/gode/domain/workbench/plugin/
│  ├─ model/valobj/PluginBundle.java                  # 包、API 版本和插槽约束
│  ├─ model/valobj/PluginIconSvg.java                 # 模型绘制的静态 SVG 图标约束
│  ├─ model/entity/WorkbenchPlugin.java               # 已安装插件、启用状态、revision
│  ├─ adapter/repository/IWorkbenchPluginRepository.java
│  └─ service/WorkbenchPluginService.java             # 安装、替换、启停、卸载及运行反馈
├─ gode-server-infrastructure/src/main/java/com/gode/infrastructure/adapter/workbench/plugin/
│  ├─ FileWorkbenchPluginRepository.java              # 本地存储、原子保存、进程锁
│  └─ tool/WorkbenchPluginTool.java                   # 模型工具参数到领域操作的适配
├─ gode-server-trigger/src/main/java/com/gode/trigger/http/
│  └─ WorkbenchPluginController.java                  # 桌面请求到领域操作的适配
└─ gode-server-app/src/main/java/com/gode/desktop/
   ├─ DesktopBackendConfiguration.java                # Spring 装配
   └─ DesktopChatServer.java                          # 本机认证与 HTTP 传输

gode-workbench/
├─ electron/workbench-plugins.cjs                      # 认证转发及独立插件页面
├─ src/lib/plugins/
│  ├─ types.ts                                        # 插槽协议、实例卸载登记
│  ├─ WorkbenchPluginProvider.tsx                      # 同步清单、协调替换和卸载
│  └─ usePluginViews.ts                               # 视图开关、标签选择、自动打开与本机恢复
└─ src/components/plugins/
   ├─ PluginSlot.tsx                                  # 将启用插件挂载到约定位置
   ├─ PluginFrame.tsx                                 # iframe、状态、主题、运行反馈
   ├─ PluginManager.tsx                               # 插件库、搜索、重新打开与启停删除
   ├─ PluginEditorTabs.tsx                            # 编辑区标签导航与插件页面
   ├─ PluginFloatingWindows.tsx                       # 应用内悬浮窗口、拖动、缩放和几何位置恢复
   ├─ PluginActions.tsx                               # 管理菜单
   ├─ PluginArtwork.tsx                               # 显示模型绘制的图标
   └─ PluginIcon.tsx                                  # 默认拼图轮廓
```

依赖方向：`trigger / infrastructure → domain`，由 `app` 连接。领域规则不依赖 Electron、HTTP、本地路径或 Spring。新工具通过原有 `PluginManager` 注册，没有向 `ReactLoopAgent` 加入插件专用逻辑。

## 完整链路

```text
用户描述需求
 → ReactLoopAgent 将 workbench_plugin Schema 发给模型
 → 模型调用 describe，读取 SDK 和插槽约定
 → 模型编写 HTML / CSS / JavaScript，调用 install
 → WorkbenchPluginTool → WorkbenchPluginService → 仓储接口
 → FileWorkbenchPluginRepository 原子保存插件包
 → 工具完成事件触发前端刷新（另有定期同步）
 → PluginSlot 挂载 PluginFrame
 → Electron 校验启用状态、revision，提供独立页面
 → 插件启动、操作、保存状态，运行结果回传 Java
 → 模型用 list / get 检查错误，以相同 ID 安装修复版本
```

## 插件包与 SDK

`workbench_plugin` 支持 `describe / list / get / install / enable / disable / remove`。安装传完整 `bundle`，同 ID 的新包替换旧版本并启用。替换和启停产生新 revision，旧页面的延迟上报不能覆盖新版本。

```json
{
  "apiVersion": 1,
  "id": "study-counter",
  "title": "练习计数器",
  "description": "记录练习次数",
  "icon": "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 64 64'><rect x='6' y='6' width='52' height='52' rx='14' fill='#2563eb'/><circle cx='32' cy='32' r='17' fill='#fff'/><path d='M32 23v18M23 32h18' stroke='#2563eb' stroke-width='5' stroke-linecap='round'/></svg>",
  "slot": "chat.composer",
  "height": 80,
  "html": "<button id='add'>完成一题 <span id='n'></span></button>",
  "css": "button{padding:8px 12px}",
  "javascript": "let n=Number(gode.state?.n)||0;const out=document.querySelector('#n');out.textContent=n;document.querySelector('#add').onclick=async()=>{out.textContent=++n;await gode.setState({n})};"
}
```

最多 32 个插件，单包源码总长最多 128000 字符。支持以下位置：

| slot | 显示位置 | 高度 |
|---|---|---|
| `chat.composer` | 聊天输入区上方 | 60–360px |
| `editor.footer` | 代码编辑器下方 | 60–360px |
| `editor.tab` | 中间编辑区的独立标签页 | 填 60–720，实际撑满编辑区 |
| `workbench.floating` | 应用内可拖动、缩放的悬浮窗口 | 初始内容高度 60–720px，可手动缩放 |

例如：「创建一个二分查找实验台，放在中间独立标签页」；「创建一个临时计算器，放在悬浮窗口」。模型安装后自动打开新标签页或窗口。插件内容应采用响应式布局，以适应实际可用空间。

标签页与代码页可以相互切换，隐藏页保持运行，保留交互状态；点击关闭会先执行 `onDispose` 再销毁实例。悬浮窗口拖动标题栏移动，拖动右下角缩放，标题栏和缩放柄也支持方向键调整。多个窗口可独立打开，点击窗口或从插件库打开会将其置前。窗口位置、尺寸与打开/关闭状态保存在桌面本机，重启可恢复，并自动约束到可见范围。

关闭标签页或窗口不会停用、卸载插件，也不会因后台轮询重新弹出。可点击插件库的插件名称或齿轮菜单「打开」重新打开。停用、删除会移除对应页面并执行清理；重新启用或安装新版本会自动打开。将同 ID 插件改到另一个插槽时，旧实例先清理，新位置再加载。

模型创建插件时直接绘制与功能对应的 SVG，放入 `icon`，随插件包保存。插件库以图片显示这段 SVG，不将它插入宿主 DOM。建议 `viewBox="0 0 64 64"`、明确配色、简洁轮廓，实际显示约 40px。修改时可以保留原图标，或按要求重绘并重新安装同 ID 的插件。

图标必须声明 SVG 命名空间和 viewBox，只支持静态图形、内部渐变和裁剪，最大 16000 字符、256 个元素、嵌套 16 层。通过 fill/stroke 等属性绘制，不包含脚本、事件、style、外链、图片或动画。图标无需下载资源。旧包缺少图标时默认拼图；旧版本已保存的图标名称继续兼容，新生成的插件使用模型绘制的 SVG。

`javascript` 是 async 函数体，可直接操作插件自己的 `document`，不支持模块导入。宿主提供：

| 接口 | 用途 |
|---|---|
| `gode.state` | 自身上次保存的 JSON 状态，初始为 null |
| `await gode.setState(value)` | 保存自身状态，最多 32768 字符 |
| `gode.onDispose(callback)` | 替换、停用、卸载前的清理回调 |
| `document.documentElement.dataset.theme` | light / dark |
| `window` 的 `gode:theme` 事件 | 主题变更通知 |
| CSS 变量 `--bg / --text / --muted / --accent / --border` | 跟随工作台配色 |

计时器保存截止时间而非每秒写盘；`onDispose` 中清理 interval、监听器。宿主最多等待清理 300ms，然后销毁旧 iframe。关闭窗口或崩溃时不能依赖异步清理完成，重要状态应在操作发生时保存。

## 存储与执行范围

插件包：Windows 默认 `D:/Gode Harness/plugins/<id>.json`，可用统一根目录 `GODE_DATA_DIR` 或单项 `GODE_PLUGIN_ROOT` 更改。启用状态和源码随包保存。自身状态：桌面 localStorage 的 `gode.workbench.plugin-state.<id>`，物理文件位于数据根目录下 `Session/Local Storage`，重新安装同 ID 时可复用。运行反馈在内存中保存，页面重新启动后再次上报。

插件在独立源的 `sandbox="allow-scripts"` iframe 中运行，通过检查来源与 revision 的消息协议保存自身状态。iframe 不获得 Node、文件系统、Key、Cookie、宿主 DOM 或 Electron IPC。CSP 禁止网络、外部依赖、表单和嵌套页面，主页面不执行插件 JavaScript。调用力扣业务接口等能力需要另行设计宿主服务接口，目前 SDK 不提供。

这一版没有复刻完整 Cordis、npm 依赖安装、服务注入或 Host 插件执行机制。

## 验证方式

隔离数据目录、独立 Electron profile、本地假模型，验证真实 Java Loop → 工具安装 → iframe 交互，以及状态保存、清理回调、热替换、报错与修复、两个插槽、主题、重启、启停和卸载。不调用用户模型，不操作用户 Cookie、日志或插件包。
