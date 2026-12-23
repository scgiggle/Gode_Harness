const fs = require("node:fs/promises");
const path = require("node:path");

// Only Electron main reads the local bridge token. Model credentials never enter this file.
function createBackendConnection(connectionFile) {
  const file = path.resolve(connectionFile);
  return async function readConnection() {
    let connection;
    try {
      const stat = await fs.stat(file);
      if (stat.size > 4096) throw new Error();
      connection = JSON.parse(await fs.readFile(file, "utf8"));
    } catch {
      throw new Error(
        "本地服务未连接，请重新启动应用；开发模式请先运行 Application",
      );
    }
    const validPort = (port) =>
      Number.isInteger(port) && port >= 1024 && port <= 65535;
    if (
      connection.service !== "gode-desktop-backend" ||
      !validPort(connection.chatPort) ||
      !validPort(connection.catalogPort) ||
      !/^[a-zA-Z0-9_-]{32,128}$/.test(connection.token || "")
    )
      throw new Error("本地服务连接信息无效，请重新启动应用和后端");
    return connection;
  };
}

module.exports = { createBackendConnection };
