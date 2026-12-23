const path = require("node:path");

/** macOS JRE 保留 Contents/Home 结构；Windows JRE 使用根目录。 */
function runtimeLayout(resourcesPath, platform = process.platform) {
  const runtime = path.join(resourcesPath, "runtime");
  const javaHome = platform === "darwin" ? path.join(runtime, "Contents", "Home") : runtime;
  return {
    javaHome,
    java: path.join(javaHome, "bin", platform === "win32" ? "java.exe" : "java"),
    jar: path.join(resourcesPath, "backend", "app.jar"),
  };
}
module.exports = { runtimeLayout };
