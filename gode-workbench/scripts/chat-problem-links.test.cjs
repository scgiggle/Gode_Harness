const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

function load(file, modules = {}, globals = {}) {
  const { outputText } = ts.transpileModule(fs.readFileSync(path.join(__dirname, "../src", file), "utf8"), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.ReactJSX },
  });
  const sandbox = { exports: {}, URL, ...globals, require: name => {
    assert.ok(name in modules, `Unexpected module ${name}`); return modules[name];
  } };
  vm.runInNewContext(outputText, sandbox);
  return sandbox.exports;
}
const links = load("lib/chat/problemLinks.ts");

test("官方题目详情链接识别为工作台导航，其他链接不误跳题目", () => {
  for (const href of ["https://leetcode.cn/problems/3sum/", "https://leetcode.com/problems/3sum",
    "https://leetcode.cn/problems/3sum/description/?source=recommend#details"]) {
    assert.equal(links.problemSlugFromHref(href), "3sum");
  }
  for (const href of ["javascript:alert(1)", "https://leetcode.cn.evil.test/problems/3sum/",
    "https://evil.test/leetcode.cn/problems/3sum/", "https://user@leetcode.cn/problems/3sum/",
    "https://leetcode.cn/problems/3sum/solutions/", "https://leetcode.cn/submissions/1/", "not a link"]) {
    assert.equal(links.problemSlugFromHref(href), null);
  }
});

test("聊天题目链接点击交给工作台回调，普通链接保留原行为", () => {
  class Element { closest() { return this.anchor; } }
  const component = load("components/MarkdownMessage.tsx", {
    react: { useMemo: build => build() },
    "react/jsx-runtime": { jsx: (type, props) => ({ type, props }) },
    dompurify: { default: { sanitize: html => html } },
    marked: { Marked: class { parse(text) { return text; } } },
    "../lib/chat/problemLinks": links,
  }, { Element });
  const opened = [];
  const rendered = component.MarkdownMessage({ text: "reply", onOpenProblem: slug => opened.push(slug) });
  let prevented = 0;
  const target = new Element();
  const click = href => {
    target.anchor = { getAttribute: () => href };
    rendered.props.onClick({ target, currentTarget: { contains: () => true }, preventDefault: () => prevented++ });
  };
  click("https://leetcode.cn/problems/3sum/");
  click("https://example.org/article");
  assert.deepEqual(opened, ["3sum"]); assert.equal(prevented, 1);
});
