const { test } = require("node:test");
const assert = require("node:assert/strict");
const path = require("node:path");
const { runtimeLayout } = require("../electron/runtime-layout.cjs");

test("Mac 应用资源目录中的 Java 使用 Contents/Home，不要求系统 PATH 或 java.exe", () => {
  const resources = path.join("Applications", "Gode Harness.app", "Contents", "Resources");
  const result = runtimeLayout(resources, "darwin");
  assert.equal(result.javaHome, path.join(resources, "runtime", "Contents", "Home"));
  assert.equal(result.java, path.join(result.javaHome, "bin", "java"));
  assert.equal(result.jar, path.join(resources, "backend", "app.jar"));
});
test("Windows 运行环境保持原有的 java.exe 布局", () => {
  const result = runtimeLayout("resources", "win32");
  assert.equal(result.java, path.join("resources", "runtime", "bin", "java.exe"));
  assert.equal(result.javaHome, path.join("resources", "runtime"));
});
