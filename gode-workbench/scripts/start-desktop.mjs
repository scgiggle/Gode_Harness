import { spawn } from "node:child_process";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const root = fileURLToPath(new URL("../", import.meta.url));
const env = { ...process.env };
delete env.ELECTRON_RUN_AS_NODE;
delete env.GODE_DESKTOP_DEV_URL;
const desktop = spawn(require("electron"), [root], {
  cwd: root,
  env,
  stdio: "inherit",
  windowsHide: false,
});
desktop.once("error", (error) => {
  console.error(error);
  process.exitCode = 1;
});
desktop.once("exit", (code) => {
  process.exitCode = code ?? 0;
});
process.once("SIGINT", () => desktop.kill());
process.once("SIGTERM", () => desktop.kill());
