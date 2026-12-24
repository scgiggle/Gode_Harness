const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs"), path = require("node:path"), vm = require("node:vm");
const ts = require("typescript");

function panel({ loggedIn = true, stored, rows = [] } = {}) {
  let cursor = 0, dirty = false, tree;
  const slots = [], effects = [], writes = [], calls = [];
  const cloud = { page: { rows, uncertainWrites: [] }, loading: false, saving: false, error: "",
    async load() { calls.push("list"); return cloud.page; }, async reconcile() { calls.push("reconcile"); return { status: "unresolved" }; },
    async save() { throw new Error("Unexpected save"); }, async acknowledge() { return true; } };
  const react = {
    useState(initial) { const index = cursor++; if (!(index in slots)) slots[index] = typeof initial === "function" ? initial() : initial;
      return [slots[index], value => { slots[index] = typeof value === "function" ? value(slots[index]) : value; dirty = true; }]; },
    useRef(initial) { const index = cursor++; return slots[index] ?? (slots[index] = { current: initial }); },
    useEffect(setup, deps) { const index = cursor++, old = slots[index]; if (!old || deps.some((v, i) => !Object.is(v, old[i]))) { slots[index] = deps; effects.push(setup); } },
  };
  const jsx = (type, props) => ({ type, props });
  const modules = { react, "react/jsx-runtime": { jsx, jsxs: jsx }, "lucide-react": {},
    "../lib/storage": { readStored: () => stored ?? null, writeStored: (key, value) => { writes.push({ key, value }); return true; } },
    "../lib/useLeetcodeNotes": { useLeetcodeNotes: () => cloud }, "./NotesPicker": { NotesPicker: "NotesPicker" } };
  const source = fs.readFileSync(path.join(__dirname, "../src/components/ProblemNotes.tsx"), "utf8");
  const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX } });
  const sandbox = { exports: {}, crypto: require("node:crypto").webcrypto, require: name => {
    if (!(name in modules)) throw Error(name); return modules[name];
  } }; vm.runInNewContext(outputText, sandbox);
  function render() { cursor = 0; dirty = false; tree = sandbox.exports.ProblemNotes({ problemSlug: "two-sum", accountSlug: loggedIn ? "alice" : undefined, onLogin() { calls.push("login"); } }); }
  async function settle() { for (let i = 0; i < 8; i++) { if (dirty || !tree) render(); while (effects.length) effects.shift()(); await Promise.resolve(); } }
  function all(node) { if (!node || typeof node !== "object") return []; return [node, ...[node.props?.children].flat(Infinity).flatMap(all)]; }
  function find(predicate) { return all(tree).find(predicate); }
  render();
  return { cloud, calls, writes, settle, render, find, all, get tree() { return tree; } };
}
const note = { id: "cloud-note", content: "云端正文", summary: "云端笔记", version: "version", updatedAt: "now" };

test("未登录只显示登录入口，登录后列表没有独立本地笔记选项", async () => {
  const loggedOut = panel({ loggedIn: false }); await loggedOut.settle();
  assert.equal(loggedOut.find(n => n.type === "textarea"), undefined);
  const login = loggedOut.find(n => n.type === "button"); login.props.onClick(); assert.deepEqual(loggedOut.calls, ["login"]);
  const p = panel({ rows: [note] }); await p.settle();
  const picker = p.find(n => n.type === "NotesPicker");
  assert.deepEqual(Array.from(picker.props.options, item => item.id), ["new", "cloud-note"]);
  assert.equal(p.find(n => n.type === "textarea").props.value, note.content);
});

test("换行规范化保存成功后使用力扣正文，不再显示假未同步状态", async () => {
  const p = panel(); await p.settle();
  p.cloud.save = async text => { p.calls.push(text); return { status: "saved", note: { ...note, content: "正文\n" } }; };
  p.find(n => n.type === "textarea").props.onChange({ target: { value: "正文\r\n" } }); await p.settle();
  p.find(n => n.props?.className === "notes-save").props.onClick(); await p.settle();
  assert.equal(p.find(n => n.type === "textarea").props.value, "正文\n");
  assert.equal(p.find(n => n.props?.role === "status").props.children, "已保存到力扣");
  assert.equal(p.find(n => n.type === "NotesPicker").props.selected, note.id);
});

test("旧本地入口的待确认保存可只读恢复为云端笔记，保留核对期间的新编辑", async () => {
  const p = panel({ stored: { selected: "local", drafts: { local: { content: "原始提交", pending: true } } } }); await p.settle();
  let resolve;
  p.cloud.reconcile = async () => { p.calls.push("reconcile"); return new Promise(r => { resolve = r; }); };
  p.find(n => n.type === "NotesPicker").props.onRefresh(); await p.settle();
  p.find(n => n.type === "textarea").props.onChange({ target: { value: "核对时继续输入" } }); await p.settle();
  resolve({ status: "saved", note: { ...note, content: "原始提交" } }); await p.settle();
  assert.deepEqual(p.calls, ["list", "reconcile"]);
  assert.equal(p.find(n => n.type === "textarea").props.value, "核对时继续输入");
  assert.equal(p.find(n => n.props?.role === "status").props.children, "已保存，新增修改尚未同步");
  assert.equal(p.find(n => n.props?.className === "notes-save").props.disabled, false);
});

test("待核对时记录原始提交正文，继续编辑不改变恢复依据", async () => {
  const p = panel(); await p.settle();
  p.cloud.save = async () => ({ status: "failed", uncertain: true });
  p.find(n => n.type === "textarea").props.onChange({ target: { value: "第一次保存" } }); await p.settle();
  p.find(n => n.props?.className === "notes-save").props.onClick(); await p.settle();
  p.find(n => n.type === "textarea").props.onChange({ target: { value: "后续改稿" } }); await p.settle();
  p.cloud.reconcile = async content => { p.calls.push(content); return { status: "unresolved" }; };
  p.find(n => n.type === "NotesPicker").props.onRefresh(); await p.settle();
  assert.deepEqual(p.calls, ["list", "第一次保存"]);
  assert.equal(p.find(n => n.props?.className === "notes-save").props.disabled, true);
  assert.equal(p.find(n => n.type === "textarea").props.value, "后续改稿");
});
