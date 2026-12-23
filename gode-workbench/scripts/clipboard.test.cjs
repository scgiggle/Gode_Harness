const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");
const { createClipboardWriter } = require("../electron/clipboard.cjs");

function fixture() {
  const writes = [];
  const frame = { url: "gode://workbench/index.html" };
  const window = { isDestroyed: () => false, webContents: { mainFrame: frame } };
  const event = { sender: window.webContents, senderFrame: frame };
  const write = createClipboardWriter({
    clipboard: { writeText: text => writes.push(text) },
    getWindow: () => window,
    trustedPage: url => url === "gode://workbench/index.html",
  });
  return { writes, frame, window, event, write };
}

test("trusted workbench copies Unicode, newlines and empty text unchanged", () => {
  const { write, event, writes } = fixture();
  write(event, "中文🙂\nconst n = 1;");
  write(event, "");
  assert.deepEqual(writes, ["中文🙂\nconst n = 1;", ""]);
});

test("rejects other windows, child frames, missing frames and navigated pages", () => {
  const { write, event, frame, writes } = fixture();
  for (const invalid of [
    { ...event, sender: {} },
    { ...event, senderFrame: { url: frame.url } },
    { ...event, senderFrame: undefined },
  ]) assert.throws(() => write(invalid, "text"), /无效的复制请求来源/);
  frame.url = "https://example.org";
  assert.throws(() => write(event, "text"), /无效的复制请求来源/);
  assert.deepEqual(writes, []);
});

test("rejects closed or absent windows and invalid or excessive payloads", () => {
  const { write, event, window, writes } = fixture();
  for (const value of [null, undefined, {}, 42, "x".repeat(4 * 1024 * 1024 + 1)]) {
    assert.throws(() => write(event, value), /复制内容必须是文本/);
  }
  window.isDestroyed = () => true;
  assert.throws(() => write(event, "text"), /无效的复制请求来源/);
  const absent = createClipboardWriter({ getWindow: () => undefined });
  assert.throws(() => absent(event, "text"), /无效的复制请求来源/);
  assert.deepEqual(writes, []);
});

function renderer(desktop, clipboard) {
  const source = fs.readFileSync(path.join(__dirname, "../src/lib/clipboard.ts"), "utf8");
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  });
  const sandbox = { exports: {}, window: { godeDesktop: desktop }, navigator: { clipboard } };
  vm.runInNewContext(outputText, sandbox);
  return sandbox.exports.copyText;
}

test("renderer prefers native clipboard even when web permission is denied", async () => {
  const writes = [];
  const copy = renderer({ writeClipboard: async text => writes.push(text) }, {
    writeText: async () => { throw new Error("web permission denied"); },
  });
  await copy("reply");
  assert.deepEqual(writes, ["reply"]);
});

test("browser preview uses web clipboard and propagates copy failures", async () => {
  const writes = [];
  await renderer(undefined, { writeText: async text => writes.push(text) })("code");
  assert.deepEqual(writes, ["code"]);
  await assert.rejects(renderer(undefined, undefined)("code"), /当前环境不支持复制/);
  const failure = new Error("native clipboard failed");
  await assert.rejects(renderer({ writeClipboard: async () => { throw failure; } }, {
    writeText: async () => assert.fail("must not mask native failures"),
  })("reply"), error => error === failure);
});

test("preload exposes only the explicit clipboard write channel", async () => {
  let bridge;
  const calls = [];
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, "../electron/preload.cjs"), "utf8"), {
    process: { platform: "win32" },
    require: name => {
      assert.equal(name, "electron");
      return {
        contextBridge: { exposeInMainWorld: (name, value) => { assert.equal(name, "godeDesktop"); bridge = value; } },
        ipcRenderer: { invoke: async (...args) => { calls.push(args); } },
      };
    },
  });
  await bridge.writeClipboard("中文\ncode");
  assert.deepEqual(calls, [["clipboard:write-text", "中文\ncode"]]);
  assert.equal(bridge.readClipboard, undefined);
  assert.equal(bridge.invoke, undefined);
});
