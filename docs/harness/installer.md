# Windows 安装版

安装版包含 Electron 工作台、Spring Boot 可执行 JAR 和 Eclipse Temurin Java 17 x64 运行环境。用户不需要安装 Java、Node、Maven 或 IDEA。首次使用在工作台设置中填写自己的模型地址、API Key 和模型；力扣账号也由使用者自行登录。

## 构建

构建机器需要 Windows x64、JDK 17+、Maven 和已安装的前端依赖。配置 `JAVA_HOME`，并将 Maven 的 bin 目录加入 PATH。在 `gode-workbench` 中运行：

```powershell
npm run desktop:dist
```

结果为 `gode-workbench/release/Gode-Harness-Setup-0.1.0-x64.exe`。只需要把这个安装包发给使用者，不需要一起发送源码、个人数据库或配置。安装程序支持选择目录、桌面快捷方式、开始菜单及卸载。

`npm run desktop:pack` 仅生成 `release/win-unpacked`，便于检查安装版程序。`npm run dev` 仍由开发者在 IDEA 中自行启动 `com.gode.Application`，不自动启动内置后端。

构建脚本先对 Java 执行 clean/package，随后从官方源下载并校验固定 SHA256 的 Temurin JRE。运行环境来源、版本和校验值在 `scripts/java-runtime.json`，其 LICENSE、NOTICE 和 legal 目录随安装包保留。构建中间文件在 `node_modules/.cache`，不会复制实际使用者的数据目录。

## 运行与存储

- 安装版主进程显式启动 `resources/runtime/bin/java.exe -jar resources/backend/app.jar`，不依赖系统 Java 或 PATH。
- 后端只监听 `127.0.0.1`，由系统分配空闲聊天和题库端口，使用每次启动新生成的桥接 token。
- Spring 装配、父进程生命周期监听和接口探测均完成后才打开主窗口。
- 正常退出会通知 Java 关闭 Spring 上下文，释放数据库、会话、线程池和插件；超时后只终止本次启动的子进程。异常退出通过父进程监视和 stdin 管道清理，下一次启动不会采信旧 token。
- 默认数据目录仍优先为 `D:/Gode Harness`；没有 D 盘或无法写入时，使用 `%APPDATA%/Gode Harness`。显式 `GODE_DATA_DIR` 可覆盖默认目录。
- 启动日志在数据目录的 `logs/desktop-backend.log`，超过 5 MB 时保留一份 `.previous`。模型设置、会话、题库和账号信息都留在使用者的数据目录，卸载不删除这些数据。

安装包当前没有配置代码签名证书，Windows 会将发布者显示为未知；正式公开分发前可以配置 Windows 代码签名。

## 验证

```powershell
node --test scripts/packaged-backend.test.cjs
```

需要先运行 `npm run desktop:prepare`。检查实际内置 Java/JAR 的启动、随机端口、未配置模型时可用、Skill 状态重启恢复、正常退出资源释放，以及宿主异常退出后的重新打开。测试数据隔离在构建缓存目录，不使用真实数据目录。
