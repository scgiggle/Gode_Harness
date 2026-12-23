import { spawn } from "node:child_process";
import { mkdir } from "node:fs/promises";
import { createRequire } from "node:module";
import path from "node:path";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const root = fileURLToPath(new URL("../", import.meta.url));
// 让 NSIS 大文件与压缩临时文件留在项目盘，避免占满系统盘 TEMP。
const temp = path.join(root, "node_modules", ".cache", "desktop-build");
await mkdir(temp, { recursive: true });
const electronDist = path.dirname(require("electron"));
const target = process.argv.includes("--dir") ? "--dir"
  : process.argv.includes("--portable") ? "portable" : "nsis";
const builder = spawn(
  process.execPath,
  [
    require.resolve("electron-builder/cli.js"),
    "--win",
    target,
    `--config.electronDist=${electronDist}`,
    "--publish=never",
  ],
  {
    cwd: root,
    env: { ...process.env, TEMP: temp, TMP: temp },
    stdio: "inherit",
    windowsHide: true,
  },
);
builder.once("error", (error) => {
  console.error(error);
  process.exitCode = 1;
});
builder.once("exit", (code) => {
  process.exitCode = code ?? 0;
});
process.once("SIGINT", () => builder.kill());
process.once("SIGTERM", () => builder.kill());
