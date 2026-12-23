# 安装包构建

构建前准备 JDK 17、Maven、Node.js，并在 `gode-workbench` 执行 `npm install`。设置 `JAVA_HOME`，确保 Maven 可从终端运行。

## Windows

在 `gode-workbench` 执行：

```powershell
npm run desktop:dist
```

安装包生成在 `gode-workbench/release/`。内含 Electron、Java 后端和运行环境，使用者无需安装开发工具。安装后填写自己的模型配置、登录力扣即可使用。

## macOS

```bash
npm run desktop:dist:mac
# 只构建一种架构
npm run desktop:dist:mac -- --arm64
npm run desktop:dist:mac -- --x64
```

在 macOS 上构建生成 DMG 和 ZIP；在 Windows 上交叉组装未签名 ZIP，还需要 Python 3.11+。Apple Silicon 与 Intel 使用各自的运行环境。

Windows 安装包尚未配置代码签名；macOS 包尚未完成 Apple 签名、公证及真机验证，正式分发前需完成这些步骤。

## 数据

打包只包含程序，不包含个人 Key、Cookie、数据库或会话。Windows 优先保存到 `D:\Gode Harness`，不可用时回退到应用数据目录；macOS 使用 `~/Library/Application Support/Gode Harness`。可通过 `GODE_DATA_DIR` 覆盖。

安装版自动管理内置 Java 后端；源码开发仍需单独启动 `com.gode.Application`。用户数据不随卸载自动删除。
