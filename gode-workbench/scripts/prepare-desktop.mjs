import { spawn } from "node:child_process";
import { createReadStream, createWriteStream } from "node:fs";
import { access, cp, mkdir, readFile, readdir, rename, rm, writeFile } from "node:fs/promises";
import { createHash, randomUUID } from "node:crypto";
import { pipeline } from "node:stream/promises";
import { Readable } from "node:stream";
import path from "node:path";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../", import.meta.url));
const cache = path.join(root, "node_modules", ".cache");
const platform = process.argv.includes("--mac") ? "darwin" : process.platform;
const arch = process.argv.includes("--arm64") ? "arm64" : process.argv.includes("--x64") ? "x64" : process.arch;
if (!["win32", "darwin"].includes(platform) || !["arm64", "x64"].includes(arch) || (platform === "win32" && arch !== "x64"))
  throw new Error("仅支持 Windows x64、macOS arm64/x64 运行环境");
const stage = path.join(cache, platform === "win32" ? "desktop-runtime" : `desktop-runtime-darwin-${arch}`);
const downloads = path.join(cache, "desktop-downloads");
const manifest = JSON.parse(await readFile(new URL(platform === "win32" ? "./java-runtime.json" : `./java-runtime-darwin-${arch}.json`, import.meta.url), "utf8"));
const javaRelative = platform === "win32" ? "bin/java.exe" : "Contents/Home/bin/java";

function run(command, args, options = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { cwd: root, stdio: "inherit", windowsHide: true, ...options });
    child.once("error", reject);
    child.once("exit", code => code === 0 ? resolve() : reject(new Error(`${path.basename(command)} 构建失败，退出码 ${code}`)));
  });
}
async function checksum(file) {
  const hash = createHash("sha256");
  for await (const chunk of createReadStream(file)) hash.update(chunk);
  return hash.digest("hex");
}
// 仅清理确定落在本项目 node_modules/.cache 中的构建目录。
async function removeCacheDirectory(directory) {
  const relative = path.relative(cache, path.resolve(directory));
  if (!relative || relative.startsWith("..") || path.isAbsolute(relative)) throw new Error("构建缓存路径无效");
  await rm(directory, { recursive: true, force: true });
}

await mkdir(stage, { recursive: true }); await mkdir(downloads, { recursive: true });
console.log("[desktop] 清理并打包 Java 后端（需要 JDK 17+ 和 Maven）");
await run(process.env.GODE_MAVEN_COMMAND || (process.platform === "win32" ? "mvn.cmd" : "mvn"), ["-q", "-DskipTests", "clean", "package"], {
  cwd: path.resolve(root, "../gode-server"), shell: process.platform === "win32",
});
const jars = (await readdir(path.resolve(root, "../gode-server/gode-server-app/target")))
  .filter(name => /^gode-harness-server-app-.*\.jar$/.test(name));
if (jars.length !== 1) throw new Error("未找到唯一的 Java 后端可执行 JAR");
await mkdir(path.join(stage, "backend"), { recursive: true });
await cp(path.resolve(root, "../gode-server/gode-server-app/target", jars[0]), path.join(stage, "backend/app.jar"));

const zip = path.join(downloads, manifest.archive);
let valid = await checksum(zip).then(sum => sum === manifest.sha256, () => false);
if (!valid) {
  console.log(`[desktop] 从 Eclipse Adoptium 下载 ${manifest.vendor} ${manifest.version}`);
  const response = await fetch(manifest.url, { signal: AbortSignal.timeout(300000) });
  if (!response.ok || !response.body) throw new Error(`Java 下载失败 HTTP=${response.status}`);
  const partial = zip + ".partial";
  await pipeline(Readable.fromWeb(response.body), createWriteStream(partial));
  if (await checksum(partial) !== manifest.sha256) { await rm(partial, { force: true }); throw new Error("Java 压缩包 SHA256 校验失败"); }
  await rename(partial, zip); valid = true;
}
const runtime = path.join(stage, "runtime");
const previous = await readFile(path.join(stage, "java-runtime.json"), "utf8").then(JSON.parse, () => null);
const exists = await access(path.join(runtime, javaRelative)).then(() => true, () => false);
if (!exists || previous?.sha256 !== manifest.sha256) {
  const extracted = path.join(cache, "java-extract-" + randomUUID());
  await mkdir(extracted, { recursive: true });
  try {
    // 参数来自环境变量，避免 PowerShell 路径包含空格或单引号时出错。
    if (platform === "win32") await run("powershell.exe", ["-NoProfile", "-NonInteractive", "-Command", "Expand-Archive -LiteralPath $env:GODE_BUILD_RUNTIME_ZIP -DestinationPath $env:GODE_BUILD_RUNTIME_EXTRACT -Force"], {
      env: { ...process.env, GODE_BUILD_RUNTIME_ZIP: zip, GODE_BUILD_RUNTIME_EXTRACT: extracted },
    });
    else await run("tar", ["-xzf", zip, "-C", extracted]);
    const entries = await readdir(extracted, { withFileTypes: true });
    const directory = entries.find(item => item.isDirectory());
    if (!directory || entries.length !== 1) throw new Error("Java 压缩包目录格式异常");
    await access(path.join(extracted, directory.name, javaRelative));
    await removeCacheDirectory(runtime);
    // 保留完整运行环境及 LICENSE/NOTICE/legal，不能只复制 java.exe。
    await cp(path.join(extracted, directory.name), runtime, { recursive: true });
  } finally { await removeCacheDirectory(extracted); }
}
await writeFile(path.join(stage, "java-runtime.json"), JSON.stringify(manifest, null, 2) + "\n");
console.log("[desktop] 后端 JAR、校验后的 Java 运行环境已就绪");
