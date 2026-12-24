const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");
const { randomUUID } = require("node:crypto");
const { createEditorBridge } = require("../electron/editor-bridge.cjs");
const { outputText } = ts.transpileModule(fs.readFileSync(path.join(__dirname, "../src/lib/languages.ts"), "utf8"), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
});
const sandbox = { exports: {} }; vm.runInNewContext(outputText, sandbox);
const languages = sandbox.exports;
const plain = value => JSON.parse(JSON.stringify(value));

test("只列出实际模板，保留官方名称和顺序、空模板及新语言", () => {
  const templates = { java: "class Solution {}", python3: "class Solution:", python: "class Solution(object):", "future-lang": "", "../bad": "bad" };
  assert.deepEqual(plain(languages.availableLanguages(templates, [
    { slug: "python3", name: "Python3" }, { slug: "java", name: "Java 21" },
    { slug: "missing", name: "not supported" }, { slug: "python3", name: "Python3" },
  ])), [
    { value: "python3", label: "Python3" }, { value: "java", label: "Java 21" },
    { value: "python", label: "Python" }, { value: "future-lang", label: "future-lang" },
  ]);
  assert.deepEqual(plain(languages.availableLanguages({ mysql: "", pythondata: "" })), [
    { value: "mysql", label: "MySQL" }, { value: "pythondata", label: "Pandas" },
  ]);
  assert.deepEqual(plain(languages.availableLanguages({ python: "py2", java: "java", cpp: "cpp", python3: "py3" })).map(x => x.value), ["cpp", "java", "python3", "python"]);
});

test("保留上次选择，SQL/Shell 题回退到该题首个真实语言，无模板不伪造 Java", () => {
  assert.equal(languages.selectLanguage([{ value: "cpp" }, { value: "java" }], "java"), "java");
  assert.equal(languages.selectLanguage([{ value: "mysql" }, { value: "mssql" }], "java"), "mysql");
  assert.equal(languages.selectLanguage([{ value: "bash" }], "python3"), "bash");
  assert.deepEqual(plain(languages.availableLanguages({})), []);
});

test("旧 Python3 草稿迁移不修改原数据，不覆盖已有 Python3，也不合并 Python2", () => {
  const original = { "1.python": "old Python3", "2.python": "legacy", "2.python3": "newer Python3", "1.java": "java" };
  const migrated = languages.migrateLegacyPythonCodes(original);
  assert.equal(migrated["1.python3"], "old Python3");
  assert.equal(migrated["2.python3"], "newer Python3");
  assert.equal(migrated["1.python"], undefined);
  assert.equal(original["1.python"], "old Python3");
  assert.equal(languages.languageLabel("python"), "Python");
  assert.equal(languages.languageLabel("python3"), "Python3");
  assert.equal(languages.editorLanguage("golang"), "go");
  assert.equal(languages.editorLanguage("pythondata"), "python");
  assert.equal(languages.editorLanguage("future-lang"), "plaintext");
  assert.equal(languages.languageFileName("cpp"), "solution.cpp");
});

test("AI 编辑器快照与修改确认支持实际语言，保留精确版本与代码", async () => {
  for (const language of ["cpp", "python3", "python", "typescript", "csharp", "golang", "mysql", "bash", "cangjie", "future-lang"]) {
    const events = [], bridge = createEditorBridge(event => events.push(event));
    const ids = { taskId: randomUUID(), requestId: randomUUID(), sessionId: randomUUID() };
    const controller = new AbortController();
    const read = bridge.execute({ ...ids, operation: "read_editor", arguments: {} }, controller.signal);
    const snapshot = { status: "read", documentId: `1.${language}`, baseVersion: "version-1", problemSlug: "two-sum", title: "两数之和", language, content: "original", editable: true };
    assert.deepEqual(bridge.reply({ ...ids, ok: true, result: snapshot }), { ok: true });
    assert.equal((await read).language, language);
    const proposalIds = { ...ids, taskId: randomUUID() };
    const edit = bridge.execute({ ...proposalIds, operation: "propose_editor_edit", arguments: { documentId: snapshot.documentId, baseVersion: snapshot.baseVersion, content: "modified", summary: "update" } }, controller.signal);
    assert.equal(events.at(-1).base.language, language);
    assert.equal(events.at(-1).base.content, "original");
    bridge.reply({ ...proposalIds, ok: true, result: { status: "applied", documentId: snapshot.documentId, baseVersion: "version-2", message: "applied" } });
    assert.equal((await edit).status, "applied");
    bridge.dispose();
  }
});
