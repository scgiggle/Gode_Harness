const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs/promises");
const { existsSync } = require("node:fs");
const path = require("node:path");
const { fork } = require("node:child_process");
const { setTimeout: delay } = require("node:timers/promises");
const { createPackagedBackend } = require("../electron/packaged-backend.cjs");
const { runtimeLayout } = require("../electron/runtime-layout.cjs");
const cache = path.resolve(__dirname, "../node_modules/.cache");
const resourcesPath = path.join(cache, process.platform === "darwin" ? `desktop-runtime-darwin-${process.arch}` : "desktop-runtime");
const available = existsSync(runtimeLayout(resourcesPath).jar) && existsSync(runtimeLayout(resourcesPath).java);

test("内置 Java 在独立目录启动，随机端口、设置和 Skill 持久化，退出后释放资源", { skip: !available, timeout: 60000 }, async () => {
  const dataRoot = await fs.mkdtemp(path.join(cache, "backend-lifecycle-test-"));
  const failures = [];
  let backend = createPackagedBackend({ resourcesPath, dataRoot, onUnexpectedExit: error => failures.push(error) });
  async function request(action, params = {}) {
    const c = await backend.readConnection();
    const r = await fetch(`http://127.0.0.1:${c.chatPort}/api/chat/${action}`, {
      method: "POST", headers: { Authorization: "Bearer " + c.token, "Content-Type": "application/json" }, body: JSON.stringify(params),
    });
    assert.equal(r.status, 200); return r.json();
  }
  try {
    await backend.start();
    const first = await backend.readConnection();
    assert.notEqual(first.chatPort, first.catalogPort);
    assert.ok(first.chatPort >= 1024 && first.catalogPort >= 1024);
    assert.equal((await request("model-settings/get")).configured, false);
    const catalog = await fetch(`http://127.0.0.1:${first.catalogPort}/api/catalog/status`);
    assert.equal(catalog.status, 200); await catalog.body.cancel();
    assert.ok((await request("skills/list")).skills.length >= 2);
    await request("skills/disable", { name: "leetcode-coach" });
    await Promise.all([backend.stop(), backend.stop()]);
    await assert.rejects(fs.access(backend.connectionFile));
    backend = createPackagedBackend({ resourcesPath, dataRoot, onUnexpectedExit: error => failures.push(error) });
    await backend.start();
    assert.equal((await request("skills/get", { name: "leetcode-coach" })).summary.enabled, false);
    await backend.stop();
    assert.deepEqual(failures, []);
  } finally { await backend.stop(); }
});

test("桌面宿主异常退出后不遗留监听，原数据目录可重新打开", { skip: !available, timeout: 60000 }, async () => {
  const dataRoot = await fs.mkdtemp(path.join(cache, "backend-parent-test-"));
  const wrapper = path.join(dataRoot, "parent.cjs");
  await fs.writeFile(wrapper, `const{createPackagedBackend}=require(${JSON.stringify(path.resolve(__dirname, "../electron/packaged-backend.cjs"))});const b=createPackagedBackend(${JSON.stringify({ resourcesPath, dataRoot })});b.start().then(async()=>process.send({connection:await b.readConnection(),file:b.connectionFile})).catch(e=>{process.send({error:e.message});process.exit(1)});`);
  const parent = fork(wrapper, [], { stdio: ["ignore", "ignore", "ignore", "ipc"], windowsHide: true });
  let connection, file;
  try {
    ({ connection, file } = await new Promise((resolve, reject) => {
      parent.once("message", value => value.error ? reject(new Error(value.error)) : resolve(value));
      parent.once("error", reject); parent.once("exit", code => reject(new Error("parent exit: " + code)));
    }));
    const closed = new Promise(resolve => parent.once("exit", resolve)); parent.kill(); await closed;
    let stopped = false;
    for (let i = 0; i < 100; i++) {
      try {
        const r = await fetch(`http://127.0.0.1:${connection.chatPort}/api/chat/status`, { signal: AbortSignal.timeout(500) });
        await r.body?.cancel();
      } catch { stopped = true; break; }
      await delay(100);
    }
    assert.ok(stopped, "Java must not leave a listening service after its desktop parent exits");
    // 操作系统强制结束进程可能留下旧桥接文件；新启动必须只接受自己的随机 token。
    const recovered = createPackagedBackend({ resourcesPath, dataRoot });
    try {
      await recovered.start();
      assert.notEqual((await recovered.readConnection()).token, connection.token);
    } finally { await recovered.stop(); }
  } finally { if (parent.exitCode === null && parent.signalCode === null) parent.kill(); }
});
