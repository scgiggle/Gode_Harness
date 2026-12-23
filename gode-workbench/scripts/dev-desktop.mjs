import { createServer } from "vite";
import { spawn } from "node:child_process";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { createServer as createPortProbe } from "node:net";

const require = createRequire(import.meta.url);
const root = fileURLToPath(new URL("../", import.meta.url));
let server;
let desktop;
let closing = false;

async function close(code = 0) {
  if (closing) return;
  closing = true;
  if (desktop && desktop.exitCode === null) desktop.kill();
  await server?.close();
  process.exitCode = code;
}

process.once("SIGINT", () => void close());
process.once("SIGTERM", () => void close());

try {
  const port = await new Promise((resolve, reject) => {
    const probe = createPortProbe();
    probe.once("error", reject);
    probe.listen(0, "127.0.0.1", () => {
      const address = probe.address();
      probe.close((error) => (error ? reject(error) : resolve(address.port)));
    });
  });
  server = await createServer({
    root,
    configFile: fileURLToPath(new URL("../vite.config.ts", import.meta.url)),
    server: {
      host: "127.0.0.1",
      port,
      strictPort: true,
      hmr: { protocol: "ws", host: "127.0.0.1", port, clientPort: port },
      cors: { origin: "gode://workbench" },
    },
  });
  await server.listen();
  const address = server.httpServer.address();
  if (!address || typeof address === "string")
    throw new Error("无法取得桌面开发服务端口");
  const env = {
    ...process.env,
    GODE_DESKTOP_DEV_URL: `http://127.0.0.1:${address.port}`,
  };
  delete env.ELECTRON_RUN_AS_NODE;
  if (!closing) {
    console.log(
      "\n正在打开 Gode Harness 桌面窗口；后端请在 IDEA 中独立运行 Application。\n",
    );
    console.log(`桌面开发服务：127.0.0.1:${address.port}`);
    desktop = spawn(require("electron"), [root], {
      cwd: root,
      env,
      stdio: "inherit",
      windowsHide: false,
    });
    desktop.once("error", (error) => {
      console.error(error);
      void close(1);
    });
    desktop.once("exit", (code) => void close(code ?? 0));
  }
} catch (error) {
  console.error(error);
  await close(1);
}
