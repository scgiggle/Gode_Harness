const fs = require("node:fs/promises");
const { createWriteStream } = require("node:fs");
const path = require("node:path");
const { spawn } = require("node:child_process");
const { randomBytes } = require("node:crypto");
const { setTimeout: delay } = require("node:timers/promises");
const { createBackendConnection } = require("./backend-connection.cjs");
const { runtimeLayout } = require("./runtime-layout.cjs");

/** 只管理本实例启动的 Java，通过 stdin 关闭；不会接管或终止 IDEA 中的后端。 */
function createPackagedBackend({ resourcesPath, dataRoot, onUnexpectedExit = () => {} }) {
  const connectionFile = path.join(dataRoot, `backend-desktop-${process.pid}.json`);
  const readConnection = createBackendConnection(connectionFile);
  const logFile = path.join(dataRoot, "logs", "desktop-backend.log");
  let child, log, exited, stopTask, stopping = false, ready = false, startupError;

  async function start() {
    const { java, javaHome, jar } = runtimeLayout(resourcesPath);
    await Promise.all([fs.access(java), fs.access(jar)]);
    await fs.mkdir(path.dirname(logFile), { recursive: true });
    const temp = path.join(dataRoot, "temp", "java");
    await fs.mkdir(temp, { recursive: true });
    // 保留上一份启动日志，避免在长期使用中无限增长。
    if (await fs.stat(logFile).then(s => s.size > 5 * 1024 * 1024, () => false)) {
      await fs.rm(logFile + ".previous", { force: true });
      await fs.rename(logFile, logFile + ".previous");
    }
    await fs.appendFile(logFile, `\n[desktop] Backend starting ${new Date().toISOString()}\n`);
    log = createWriteStream(logFile, { flags: "a" });
    log.on("error", () => { startupError = new Error("后端日志无法写入，请检查数据目录权限和磁盘空间"); });
    const env = { ...process.env };
    for (const key of Object.keys(env)) {
      if (key.startsWith("GODE_") || ["JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH"].includes(key)) delete env[key];
    }
    const token = randomBytes(32).toString("hex");
    Object.assign(env, {
      GODE_DATA_DIR: dataRoot,
      GODE_CHAT_PORT: "0", GODE_CATALOG_PORT: "0",
      GODE_CHAT_TOKEN: token, GODE_DESKTOP_MANAGED: "true",
      GODE_DESKTOP_PARENT_PID: String(process.pid),
      GODE_BACKEND_CONNECTION_FILE: connectionFile,
      JAVA_HOME: javaHome, TEMP: temp, TMP: temp,
    });
    child = spawn(java, ["-Dfile.encoding=UTF-8", `-Djava.io.tmpdir=${temp}`, "-jar", jar], {
      cwd: dataRoot, env, windowsHide: true, stdio: ["pipe", "pipe", "pipe"],
    });
    child.stdin.on("error", () => {});
    let readiness = "", managedReady = false;
    child.stdout.on("data", chunk => {
      readiness = (readiness + chunk.toString("utf8")).slice(-2048);
      if (readiness.includes("[desktop] managed-ready")) managedReady = true;
    });
    child.stdout.pipe(log, { end: false }); child.stderr.pipe(log, { end: false });
    child.on("error", () => { startupError = new Error("内置 Java 后端无法启动"); });
    exited = new Promise(resolve => child.once("close", (code, signal) => {
      log.end();
      resolve({ code, signal });
      if (ready && !stopping) onUnexpectedExit(new Error(`本地服务已退出，请重新打开应用。日志：${logFile}`));
    }));
    try {
      const deadline = Date.now() + 60000;
      while (Date.now() < deadline) {
        if (stopping) throw new Error("应用正在关闭");
        if (startupError) throw startupError;
        if (child.exitCode !== null || child.signalCode !== null) throw new Error("Java 后端启动失败");
        try {
          const connection = await readConnection();
          if (managedReady && connection.token === token) {
            const response = await fetch(`http://127.0.0.1:${connection.chatPort}/api/chat/status`, {
              headers: { Authorization: "Bearer " + token }, signal: AbortSignal.timeout(1000),
            });
            await response.body?.cancel();
            if (response.ok) { ready = true; return; }
          }
        } catch { /* Spring 尚未就绪；仅接受本次启动的 token。 */ }
        await delay(100);
      }
      throw new Error("本地服务启动超时");
    } catch (error) {
      await stop();
      throw new Error(`${error.message}\n日志：${logFile}`);
    }
  }

  function stop() {
    if (stopTask) return stopTask;
    stopping = true;
    stopTask = (async () => {
      if (!child) return;
      if (child.exitCode === null && child.signalCode === null) {
        child.stdin.end("shutdown\n");
        let timer;
        const closed = await Promise.race([exited.then(() => true), new Promise(resolve => { timer = setTimeout(() => resolve(false), 12000); })]);
        clearTimeout(timer);
        if (!closed) { child.kill(); await exited; }
      } else await exited;
      // Java 正常关闭会撤回桥接文件；强制退出也只清理本实例的文件。
      await fs.rm(connectionFile, { force: true });
    })();
    return stopTask;
  }
  return { start, stop, readConnection, connectionFile, logFile };
}
module.exports = { createPackagedBackend };
