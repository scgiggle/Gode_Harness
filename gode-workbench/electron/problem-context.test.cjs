const { test } = require("node:test");
const assert = require("node:assert/strict");
const { problemContext } = require("./problem-context.cjs");

test("explicit empty selection and code omission remain distinguishable from legacy payload", () => {
  assert.equal(problemContext(undefined), undefined);
  assert.deepEqual(problemContext({ problem: null, includeCode: false, code: null }), { problem: null, includeCode: false, code: null });
  assert.throws(() => problemContext({ problem: null, includeCode: true, code: { language: "java", text: "" } }));
  assert.throws(() => problemContext({ problem: { slug: "a", text: "题目" }, includeCode: false, code: { language: "java", text: "x" } }));
});

test("snapshot preserves exact code whitespace and does not share mutable renderer objects", () => {
  const input = { problem: { slug: "two-sum", text: "题目" }, includeCode: true, code: { language: "python", text: "  x\n" } };
  const snapshot = problemContext(input);
  input.code.text = "changed";
  assert.equal(snapshot.code.text, "  x\n");
});

test("invalid nested fields, primitive coercion and total size are rejected", () => {
  assert.throws(() => problemContext({ problem: { slug: "a", text: "b", extra: "untrusted" }, includeCode: false, code: null }));
  assert.throws(() => problemContext({ problem: null, includeCode: "false", code: null }));
  assert.throws(() => problemContext({ problem: { slug: "a", text: "x".repeat(100000) }, includeCode: true,
    code: { language: "java", text: "x".repeat(100000) } }));
});
