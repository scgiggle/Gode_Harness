# 桌面模型设置

启动 IDEA 中的 `com.gode.Application`，然后运行桌面 `npm run dev`。无需模型环境变量。
代码升级后需重启后端和桌面一次，此后修改模型设置不需要重启。

## 使用

左下角齿轮 → 工作台设置 → 模型连接：

1. 填写 API 地址，例如 `http://127.0.0.1:8317/v1`，或完整的 `/v1/chat/completions` 地址。
2. 填写服务接受的原始 API Key，不带 `Bearer `。
3. 点击「获取模型」后选择，或手动输入模型 ID。模型列表按 ID 去重；服务不支持 `/models` 时可直接手填。
4. 点击「测试连接」，实际使用当前草稿向选定模型发送一次无工具的简短流式请求；不写聊天记录，不保存设置。测试上限 30 秒。
5. 点击「保存配置」，下一轮对话生效。正在回复或取消后尚未收尾时，需要等待完成再保存。

支持 Chat Completions 兼容服务，基础域名会补 `/v1/chat/completions`，带路径的基础地址会补 `/chat/completions`。
模型获取地址是同一前缀下的 `/models`，不会跨重定向转发 Key。
测试成功表明简短流式聊天可用；工具调用等能力仍取决于所选模型和服务。

高级设置包含最大输出 tokens、上下文窗口、思考强度、响应超时、输出参数名称（`max_tokens` / `max_completion_tokens`）、自动上下文压缩及流式用量统计。
上下文窗口默认 `128000`，按实际模型调整；过小的窗口与输出预留或压缩预算冲突时会拒绝保存。
思考强度默认留空，不向服务传此参数；按服务支持情况填写。

## 本地存储与优先级

配置保存在 `D:/Gode Harness/config/model.json`，包含地址、Key、模型和高级参数。该文件包含本机使用的凭据；后端读取文件，页面只收到「是否已配置 Key」，不会读回原 Key。已有 Key 时输入框留空表示沿用；改变地址时必须明确输入 Key。

`GODE_DATA_DIR` 覆盖时使用 `<GODE_DATA_DIR>/config/model.json`。配置不进入会话日志、连接信息文件、浏览器 localStorage 或模型消息。文件写入使用临时文件替换；写入失败保留现有配置和运行模型。

已保存的模型字段优先于 `GODE_LLM_*` 等对应环境变量。未保存时兼容原环境变量；没有完整环境配置时后端仍能启动、查看历史，发送消息时提示先配置模型。
模型切换会用已有 SessionLog 重建空闲的 Loop，保留会话 ID、历史和轮次；重启后仍使用保存的模型。

## 代码位置

- domain：`ModelConfiguration` / `IModelConfigurationStore` 定义配置及存储端口；`ILlmRuntimeFactory` 定义创建运行时、获取模型和规范地址的能力。
- infrastructure：`FileModelConfigurationStore` 负责本地 JSON 原子替换；`ChatCompletionsModelPlugin` 提供模型工厂并管理线程池，`ChatCompletionsRuntimeFactory` 负责协议装配和模型列表请求。
- app：`HarnessRuntimeConfiguration` 选择并启动模型提供方；`desktop/model/ModelConfigurationService` 处理配置用例，通过工厂获取模型和进行流式探测；`DesktopChatServer` 提供受认证接口并在会话锁内切换模型。
- Electron：`electron/model-settings.cjs`，仅可信主窗口可通过 IPC 请求本机接口。
- React：`components/settings/ModelSettingsPanel.tsx`，草稿表单及状态反馈。

接口为 `POST /api/chat/model-settings/get`、`models`、`test`、`save`，沿用现有本机 Bearer 桥接认证，不允许浏览器跨域。
