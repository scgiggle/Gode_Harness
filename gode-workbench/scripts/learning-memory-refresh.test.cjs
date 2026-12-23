const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

function panel(view = "memories") {
  const effects = [], calls = [];
  let listener, unsubscribed = false;
  const desktop = {
    learningCoach: async (action, args) => { calls.push({ action, args }); return { memories: [], problems: [] }; },
    onLearningChanged: callback => { listener = callback; return () => { unsubscribed = true; listener = undefined; }; },
  };
  const modules = {
    react: { useCallback: fn => fn, useRef: current => ({ current }), useState: value => [value, () => {}], useEffect: fn => effects.push(fn) },
    "react/jsx-runtime": { jsx: () => ({}), jsxs: () => ({}) },
    "lucide-react": {}, "../../lib/learning/useMistakeBook": { learningError: String }, "../ProblemListRow": {},
  };
  const source = fs.readFileSync(path.join(__dirname, "../src/components/learning/LearningSidebarPanel.tsx"), "utf8");
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX } });
  const sandbox = { exports: {}, window: { godeDesktop: desktop }, require: name => modules[name] };
  vm.runInNewContext(outputText, sandbox);
  sandbox.exports.LearningSidebarPanel({ owner: "leetcode:alice", view, problem: { id: 1, title: "两数之和", slug: "two-sum" }, onOpenProblem() {} });
  const cleanups = effects.map(setup => setup());
  return { calls, emit: event => listener?.(event), close: () => cleanups.forEach(fn => fn?.()), get unsubscribed() { return unsubscribed; } };
}

test("打开的记忆面板仅在同账号记忆变化时刷新，关闭后撤销监听", async () => {
  const memory = panel();
  assert.equal(memory.calls.length, 1);
  memory.emit({ kind: "notes", owner: "leetcode:alice" });
  memory.emit({ kind: "memories", owner: "leetcode:bob" });
  assert.equal(memory.calls.length, 1);
  memory.emit({ kind: "memories", owner: "leetcode:alice" });
  assert.equal(memory.calls.length, 2);
  assert.equal(memory.calls[1].action, "memories");
  assert.equal(memory.calls[1].args.owner, "leetcode:alice");
  memory.close(); assert.equal(memory.unsubscribed, true);
  memory.emit({ kind: "memories", owner: "leetcode:alice" });
  assert.equal(memory.calls.length, 2);
});

test("相似题面板不订阅记忆变化，不触发无关请求", () => {
  const similar = panel("recommend");
  similar.emit({ kind: "memories", owner: "leetcode:alice" });
  assert.equal(similar.calls.length, 1); assert.equal(similar.calls[0].action, "recommend");
  similar.close();
});
