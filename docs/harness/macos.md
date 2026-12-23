# macOS 打包

Mac 版复用同一套 React、Java Loop 和数据模型。`electron/runtime-layout.cjs` 选择 Mac JRE 的 `runtime/Contents/Home/bin/java`，Windows 仍使用 `runtime/bin/java.exe`。两种架构各自内置对应 Java 运行环境，不要求使用者安装 Java、Node 或 IDEA。

## 当前产物

`gode-workbench/release` 中：

- `Gode-Harness-0.1.0-macOS-arm64-unsigned.zip`：Apple Silicon，M1/M2/M3/M4 等。
- `Gode-Harness-0.1.0-macOS-x64-unsigned.zip`：Intel Mac。

两份基于 Electron 45.2.3，最低系统为 macOS 13。它们是在 Windows 上交叉组装的未签名测试包，尚未完成 Mac 真机运行验证，没有 Apple Developer ID 签名或公证，不能当作已验证的正式分发版。

## 使用

完整解压 ZIP，保留 `.app` 与“首次打开.command”在同一目录。运行该脚本，为自己的这份应用建立本机 ad-hoc 签名，再打开应用。如果系统阻止脚本，打开终端，输入 `bash` 和空格，拖入该脚本，按回车。

该脚本先核对同目录应用的 bundle ID，只为该应用处理 quarantine 属性和本地签名，不需要 sudo，不关闭系统 Gatekeeper。后续可将 `.app` 移入 Applications，直接打开。首次运行在设置中配置模型地址、Key 和模型。

数据位于 `~/Library/Application Support/Gode Harness`。关闭主窗口会隐藏到 Dock，点击 Dock 图标恢复，`Cmd+Q` 完全退出并关闭内置后端。Mac 标题栏为系统窗口按钮留出位置，主题切换不调用 Windows 专用的标题栏覆盖接口。

## 构建命令

准备 Node.js、JDK 17+、Maven 和前端依赖。在 `gode-workbench` 中：

```bash
npm run desktop:dist:mac
# 或只构建一种芯片：
npm run desktop:dist:mac -- --arm64
npm run desktop:dist:mac -- --x64
```

在 Mac 上运行会通过 electron-builder 生成 `.dmg` 与 `.zip`，可以按 electron-builder 的标准方式配置 Apple 签名和公证。未配置 Apple 凭据时不能视作已公证版本。

在 Windows 上运行会用 Python 3.11+ 直接组装 `.app.zip`，不会在 NTFS 上展开 Mac Framework 的文件链接。Python 仅使用标准库。源码 `.asar`、后端 JAR、官方 Mac Electron 和 Temurin JRE 被放入同一应用；不会复制开发者的模型设置、Cookie 或数据库。

官方二进制版本及 SHA256 固定在 `scripts/electron-mac.json` 与 `scripts/java-runtime-darwin-{arch}.json`。两个架构独立，不能混用。版本升级时需同步更新这些校验值。第三方许可证随应用保留。

## 已做的检查及限制

构建会验证下载文件 SHA256、ZIP CRC、主程序及 Java 的 Mach-O 架构和执行权限、Framework/JRE 符号链接链、主程序和所有 Helper 的 plist 与可执行文件匹配关系。已在 Windows 回归验证内置后端的启动、状态持久化、关闭和异常退出恢复。

以上静态检查不能代替在两种芯片的 Mac 上验证首次签名、GUI 启动、力扣登录及模型调用。正式分享前，应完成 Mac 实机验证；公开分发还应使用 Apple Developer ID 签名和公证。
