const fs = require("node:fs");
const path = require("node:path");

/** 保留 D 盘约定；没有 D 盘或无写入权限时使用当前用户的应用数据目录。 */
function resolveDataRoot({ env = process.env, platform = process.platform, appData }) {
  function writable(directory) {
    fs.mkdirSync(directory, { recursive: true });
    const probe = path.join(directory, `.write-check-${process.pid}`);
    const fd = fs.openSync(probe, "wx");
    fs.closeSync(fd); fs.unlinkSync(probe);
    return directory;
  }
  if (env.GODE_DATA_DIR?.trim()) return writable(path.resolve(env.GODE_DATA_DIR));
  if (platform === "win32") {
    try { return writable("D:/Gode Harness"); } catch { /* 其他电脑不一定有 D 盘。 */ }
  }
  return writable(path.join(appData, "Gode Harness"));
}
module.exports = { resolveDataRoot };
