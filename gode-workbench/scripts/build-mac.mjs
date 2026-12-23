import { spawn } from "node:child_process";
import { cp, mkdir, readFile } from "node:fs/promises";
import { createRequire } from "node:module";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { createPackage } from "@electron/asar";

const require = createRequire(import.meta.url);
const root = fileURLToPath(new URL("../", import.meta.url));
const arches = process.argv.includes("--arm64") ? ["arm64"] : process.argv.includes("--x64") ? ["x64"] : ["arm64", "x64"];
function run(command, args, extra = {}) {
  return new Promise((resolve, reject) => {
    const task = spawn(command, args, { cwd: root, stdio: "inherit", windowsHide: true, ...extra });
    task.once("error", reject);
    task.once("exit", code => code === 0 ? resolve() : reject(new Error(`Mac 构建失败：${path.basename(command)} exit=${code}`)));
  });
}
const npm = process.platform === "win32" ? "npm.cmd" : "npm";
if (process.platform === "darwin") {
  await run(npm, ["run", "build"]);
  for (const arch of arches) {
    await run(process.execPath, ["scripts/prepare-desktop.mjs", "--mac", `--${arch}`]);
    await run(process.execPath, [require.resolve("electron-builder/cli.js"), "--mac", "dmg", "zip", `--${arch}`, "--publish=never"]);
  }
} else {
  console.log("[mac] 跨平台构建未签名 .app.zip；原生 DMG、签名和运行测试需要 macOS。");
  const pinnedElectron = JSON.parse(await readFile(path.join(root, "scripts/electron-mac.json"), "utf8"));
  if (require("electron/package.json").version !== pinnedElectron.version)
    throw new Error("Electron 版本已变化，请先更新 electron-mac.json 中的官方版本和校验值");
  await run(process.execPath, ["scripts/prepare-desktop.mjs"]);
  await run(npm, ["run", "build"], { shell: process.platform === "win32" });
  const staging = path.join(root, "node_modules/.cache/mac-app-source-" + Date.now());
  await mkdir(staging, { recursive: true });
  for (const name of ["dist", "electron", "desktop-assets"]) await cp(path.join(root, name), path.join(staging, name), { recursive: true });
  await cp(path.join(root, "package.json"), path.join(staging, "package.json"));
  const appAsar = path.join(root, "node_modules/.cache/mac-app.asar");
  await createPackage(staging, appAsar);
  const pkg = JSON.parse(await readFile(path.join(root, "package.json"), "utf8"));
  await run(process.env.PYTHON || "python", ["scripts/package-mac-archive.py", "--version", pkg.version, "--asar", appAsar, "--arch", ...arches]);
}
