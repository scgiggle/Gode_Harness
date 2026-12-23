const {
  app,
  BrowserWindow,
  clipboard,
  dialog,
  ipcMain,
  Menu,
  net,
  protocol,
  session,
  shell,
} = require("electron");
const path = require("node:path");
const fs = require("node:fs");
const { pathToFileURL } = require("node:url");
const { createLeetcodeAccount } = require("./leetcode-account.cjs");
const { createCatalogProblemResolver } = require("./leetcode-catalog-identities.cjs");
const { createClipboardWriter } = require("./clipboard.cjs");
const { videoPlayerDocument } = require("./leetcode-video-player.cjs");
const { createLoopChat } = require("./loop-chat.cjs");
const { createEditorBridge } = require("./editor-bridge.cjs");
const { createLearningClient } = require("./learning/learning-client.cjs");
const { createBackendConnection } = require("./backend-connection.cjs");
const { createPackagedBackend } = require("./packaged-backend.cjs");
const { resolveDataRoot } = require("./data-root.cjs");
const {
  createWorkbenchPlugins,
  pluginDocument,
} = require("./workbench-plugins.cjs");

app.setName("Gode Harness");
// 与 Java WorkbenchPaths 保持一致：统一根目录，显式配置可覆盖默认值。
const dataRoot = resolveDataRoot({ appData: app.getPath("appData") });
const userData = path.resolve(
  app.commandLine.getSwitchValue("user-data-dir") || dataRoot,
);
fs.mkdirSync(userData, { recursive: true });
fs.mkdirSync(path.join(userData, "Session"), { recursive: true });
app.setPath("userData", userData);
app.setPath("sessionData", path.join(userData, "Session"));
const packagedBackend = app.isPackaged ? createPackagedBackend({
  resourcesPath: process.resourcesPath, dataRoot,
  onUnexpectedExit: error => {
    dialog.showErrorBox("Gode Harness 本地服务已退出", error.message);
    app.quit();
  },
}) : undefined;
const readBackendConnection = packagedBackend?.readConnection || createBackendConnection(
  process.env.GODE_BACKEND_CONNECTION_FILE?.trim()
    ? process.env.GODE_BACKEND_CONNECTION_FILE
    : path.join(dataRoot, "backend-connection.json"),
);
const workbenchPlugins = createWorkbenchPlugins(readBackendConnection);
const skillLibrary = require("./skill-library.cjs").createSkillLibrary(readBackendConnection);
const modelSettings = require("./model-settings.cjs").createModelSettings(readBackendConnection);

protocol.registerSchemesAsPrivileged([
  {
    scheme: "gode",
    privileges: {
      standard: true,
      secure: true,
      supportFetchAPI: true,
      corsEnabled: true,
    },
  },
]);

const devUrl = !app.isPackaged ? process.env.GODE_DESKTOP_DEV_URL : undefined;
if (devUrl && !/^http:\/\/127\.0\.0\.1:\d+$/.test(devUrl))
  throw new Error("无效的桌面开发服务地址");
let mainWindow;
let quitting = false;
let leetcodeAccount;
let loopChat;
let editorBridge;
let learningClient;
let learningAccountScope;
function learningChanged(event) {
  if (mainWindow && !mainWindow.isDestroyed() && trustedPage(mainWindow.webContents.getURL()))
    mainWindow.webContents.send("learning:changed", event);
}
const hasInstanceLock = app.requestSingleInstanceLock();
if (!hasInstanceLock) app.quit();
app.on("second-instance", () => {
  if (!mainWindow) return;
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
});

function trustedPage(url) {
  try {
    const parsed = new URL(url);
    return (
      parsed.protocol === "gode:" &&
      parsed.hostname === "workbench" &&
      parsed.pathname === "/index.html"
    );
  } catch {
    return false;
  }
}

function openExternal(url) {
  try {
    const parsed = new URL(url);
    if (
      parsed.protocol === "https:" &&
      parsed.hostname === "leetcode.cn" &&
      !parsed.username &&
      !parsed.password
    ) {
      void shell.openExternal(parsed.href);
    }
  } catch {
    /* 非预期链接不离开工作台。 */
  }
}

function createWindow() {
  mainWindow = new BrowserWindow({
    title: "Gode Harness",
    width: 1536,
    height: 960,
    minWidth: 1000,
    minHeight: 700,
    backgroundColor: "#eceef1",
    show: false,
    icon: path.join(__dirname, process.platform === "darwin" ? "../desktop-assets/icon.png" : "../desktop-assets/icon.ico"),
    titleBarStyle: process.platform === "darwin" ? "hiddenInset" : "hidden",
    ...(process.platform === "darwin"
      ? { trafficLightPosition: { x: 14, y: 16 } }
      : { titleBarOverlay: { color: "#eceef1", symbolColor: "#20242b", height: 44 } }),
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
    },
  });
  mainWindow.once("ready-to-show", () => mainWindow?.show());
  mainWindow.on("close", event => {
    if (process.platform === "darwin" && !quitting) {
      event.preventDefault();
      mainWindow.hide();
    }
  });
  mainWindow.on("closed", () => {
    leetcodeAccount?.dispose();
    loopChat?.dispose();
    mainWindow = undefined;
  });
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    openExternal(url);
    return { action: "deny" };
  });
  mainWindow.webContents.on("will-navigate", (event, url) => {
    if (!trustedPage(url)) {
      event.preventDefault();
      openExternal(url);
    }
  });
  mainWindow.webContents.on("will-attach-webview", (event) =>
    event.preventDefault(),
  );
  mainWindow.webContents.on(
    "did-start-navigation",
    (_event, _url, inPlace, mainFrame) => {
      if (mainFrame && !inPlace) loopChat?.cancelActive();
    },
  );
  mainWindow.webContents.on("render-process-gone", () =>
    loopChat?.cancelActive(),
  );
  mainWindow.webContents.on("did-fail-load", (_event, code, description) => {
    if (code !== -3)
      dialog.showErrorBox(
        "Gode Harness 启动失败",
        `${description}\n请先运行 npm run build，或使用 npm run dev 启动开发模式。`,
      );
  });
  void mainWindow.loadURL("gode://workbench/index.html");
}

if (hasInstanceLock)
  app
    .whenReady()
    .then(async () => {
      await packagedBackend?.start();
      Menu.setApplicationMenu(process.platform === "darwin"
        ? Menu.buildFromTemplate([{ role: "appMenu" }, { role: "editMenu" }, { role: "windowMenu" }])
        : null);
      session.defaultSession.setPermissionRequestHandler(
        (_contents, _permission, callback) => callback(false),
      );
      session.defaultSession.setPermissionCheckHandler(() => false);
      const dist = path.resolve(__dirname, "../dist");
      protocol.handle("gode", async (request) => {
        const url = new URL(request.url);
        if (url.hostname === "leetcode-video" && url.pathname === "/index.html" && request.method === "GET") {
          const document = videoPlayerDocument();
          return new Response(document.html, { headers: {
            "Content-Type": "text/html; charset=utf-8", "Content-Security-Policy": document.csp,
            "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
          } });
        }
        if (url.hostname === "plugins" && request.method === "GET") {
          const match = /^\/([a-z][a-z0-9-]{0,63})\/([0-9a-f-]{36})$/.exec(
            url.pathname,
          );
          if (!match) return new Response("Not found", { status: 404 });
          try {
            const plugin = await workbenchPlugins("get", { id: match[1] });
            if (!plugin.enabled || plugin.revision !== match[2])
              return new Response("Not found", { status: 404 });
            const document = pluginDocument(plugin);
            return new Response(document.html, {
              headers: {
                "Content-Type": "text/html; charset=utf-8",
                "Content-Security-Policy": document.csp,
                "Cache-Control": "no-store",
                "X-Content-Type-Options": "nosniff",
              },
            });
          } catch {
            return new Response("Plugin unavailable", { status: 503 });
          }
        }
        if (url.hostname !== "workbench" || request.method !== "GET")
          return new Response("Not found", { status: 404 });
        if (devUrl) return net.fetch(`${devUrl}${url.pathname}${url.search}`);
        let decoded;
        try {
          decoded = decodeURIComponent(url.pathname);
        } catch {
          return new Response("Bad request", { status: 400 });
        }
        const filePath = path.resolve(dist, `.${decoded}`);
        const relative = path.relative(dist, filePath);
        if (relative.startsWith("..") || path.isAbsolute(relative))
          return new Response("Forbidden", { status: 403 });
        try {
          const response = await net.fetch(pathToFileURL(filePath).href);
          const headers = new Headers(response.headers);
          headers.set(
            "Content-Security-Policy",
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https://pic.leetcode.cn https://pic.leetcode-cn.com https://assets.leetcode.cn https://assets.leetcode.com https://assets.leetcode-cn.com https://static.leetcode-cn.com; media-src https://pic.leetcode.cn https://pic.leetcode-cn.com https://assets.leetcode.cn https://assets.leetcode.com https://assets.leetcode-cn.com https://static.leetcode-cn.com https://video.leetcode.cn https://video.leetcode-cn.com; font-src 'self' data:; worker-src 'self' blob:; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-src gode://plugins gode://leetcode-video",
          );
          return new Response(response.body, {
            status: response.status,
            headers,
          });
        } catch {
          return new Response("Not found", { status: 404 });
        }
      });
      ipcMain.on("desktop:theme", (event, theme) => {
        if (
          !mainWindow ||
          event.sender !== mainWindow.webContents ||
          !trustedPage(event.senderFrame?.url) ||
          !["dark", "light"].includes(theme)
        )
          return;
        if (process.platform !== "darwin") mainWindow.setTitleBarOverlay(
          theme === "dark"
            ? { color: "#17191e", symbolColor: "#bcc6d5" }
            : { color: "#eceef1", symbolColor: "#20242b" },
        );
      });
      ipcMain.handle("clipboard:write-text", createClipboardWriter({
        clipboard, getWindow: () => mainWindow, trustedPage,
      }));
      ipcMain.handle("catalog:request", async (event, action, params = {}) => {
        if (
          !mainWindow ||
          event.sender !== mainWindow.webContents ||
          !trustedPage(event.senderFrame?.url)
        )
          throw new Error("无效的题库请求来源");
        const { catalogPort: port } = await readBackendConnection();
        const routes = {
          status: "status",
          sync: "sync",
          problems: "problems",
          detail: "detail",
        };
        if (!Object.hasOwn(routes, action)) throw new Error("不支持的题库操作");
        const url = new URL(
          `http://127.0.0.1:${port}/api/catalog/${routes[action]}`,
        );
        if (action === "problems") {
          const skip = Number(params?.skip ?? 0);
          if (!Number.isSafeInteger(skip) || skip < 0 || skip > 30000)
            throw new Error("分页参数错误");
          url.searchParams.set("skip", String(skip));
          url.searchParams.set("limit", "500");
        }
        if (action === "detail") {
          if (
            typeof params?.slug !== "string" ||
            !/^[a-zA-Z0-9-]{1,180}$/.test(params.slug)
          )
            throw new Error("题目链接格式错误");
          url.searchParams.set("slug", params.slug);
        }
        const response = await fetch(url, {
          method: action === "sync" ? "POST" : "GET",
          signal: AbortSignal.timeout(action === "detail" ? 90000 : 10000),
        });
        const body = await response.json();
        if (!response.ok)
          throw new Error(body.error || `题库接口 HTTP ${response.status}`);
        return body;
      });
      leetcodeAccount = createLeetcodeAccount({
        session,
        BrowserWindow,
        resolveProblemTitles: createCatalogProblemResolver(readBackendConnection),
        getParent: () => mainWindow,
        storageDir: path.join(userData, "leetcode-progress"),
        onChange: (state) => {
          const scope = `${state.user?.slug ?? "local"}:${state.verified}`;
          if (learningAccountScope !== undefined && scope !== learningAccountScope) loopChat?.cancelActive();
          learningAccountScope = scope;
          if (
            mainWindow &&
            !mainWindow.isDestroyed() &&
            trustedPage(mainWindow.webContents.getURL())
          )
            mainWindow.webContents.send("leetcode:account-changed", state);
        },
      });
      ipcMain.handle("leetcode:account", async (event, action) => {
        if (
          !mainWindow ||
          event.sender !== mainWindow.webContents ||
          event.senderFrame !== mainWindow.webContents.mainFrame ||
          !trustedPage(event.senderFrame.url)
        )
          throw new Error("无效的账号请求来源");
        return leetcodeAccount.request(action);
      });
      ipcMain.handle("leetcode:submission", (event, action, params) => {
        if (
          !mainWindow ||
          event.sender !== mainWindow.webContents ||
          event.senderFrame !== mainWindow.webContents.mainFrame ||
          !trustedPage(event.senderFrame.url)
        )
          throw new Error("无效的力扣提交请求来源");
        return leetcodeAccount.submission(action, params);
      });
      ipcMain.handle("leetcode:solutions", (event, action, params) => {
        if (!mainWindow || event.sender !== mainWindow.webContents ||
          event.senderFrame !== mainWindow.webContents.mainFrame ||
          !trustedPage(event.senderFrame.url))
          throw new Error("无效的题解请求来源");
        return leetcodeAccount.solution(action, params);
      });
      ipcMain.handle("leetcode:favorites", (event, action, params) => {
        if (!mainWindow || event.sender !== mainWindow.webContents ||
          event.senderFrame !== mainWindow.webContents.mainFrame ||
          !trustedPage(event.senderFrame.url))
          throw new Error("无效的收藏请求来源");
        return leetcodeAccount.favorite(action, params);
      });
      ipcMain.handle("leetcode:notes", (event, action, params) => {
        if (!mainWindow || event.sender !== mainWindow.webContents ||
          event.senderFrame !== mainWindow.webContents.mainFrame ||
          !trustedPage(event.senderFrame.url))
          throw new Error("无效的笔记请求来源");
        return leetcodeAccount.note(action, params);
      });
      learningClient = createLearningClient({ resolveConnection: readBackendConnection, account: leetcodeAccount, onChange: learningChanged });
      ipcMain.handle("learning:coach", async (event, action, params) => {
        if (!mainWindow || event.sender !== mainWindow.webContents || event.senderFrame !== mainWindow.webContents.mainFrame || !trustedPage(event.senderFrame.url))
          throw new Error("无效的学习请求来源");
        try { return await learningClient.coach(action, params); }
        catch (cause) { return { __godeLearningError: cause instanceof Error ? cause.message : "学习服务未连接" }; }
      });
      ipcMain.handle("learning:mistakes", (event, action, params) => {
        if (!mainWindow || event.sender !== mainWindow.webContents || event.senderFrame !== mainWindow.webContents.mainFrame || !trustedPage(event.senderFrame.url))
          throw new Error("无效的错题本请求来源");
        return learningClient.request(action, params);
      });
      editorBridge = createEditorBridge(frame => {
        if (!mainWindow || mainWindow.isDestroyed() || !trustedPage(mainWindow.webContents.getURL())) throw new Error("编辑器页面未连接");
        mainWindow.webContents.send("editor:request", frame);
      });
      ipcMain.handle("editor:reply", (event, reply) => {
        if (!mainWindow || event.sender !== mainWindow.webContents || event.senderFrame !== mainWindow.webContents.mainFrame || !trustedPage(event.senderFrame.url))
          throw new Error("无效的编辑器请求来源");
        return editorBridge.reply(reply);
      });
      loopChat = createLoopChat({
        resolveConnection: readBackendConnection,
        learning: learningClient,
        editor: editorBridge,
        onLearningChanged: learningChanged,
        onEvent: (frame) => {
          if (
            mainWindow &&
            !mainWindow.isDestroyed() &&
            trustedPage(mainWindow.webContents.getURL())
          )
            mainWindow.webContents.send("chat:event", frame);
        },
      });
      ipcMain.handle("chat:request", (event, action, params) => {
        if (
          !mainWindow ||
          event.sender !== mainWindow.webContents ||
          event.senderFrame !== mainWindow.webContents.mainFrame ||
          !trustedPage(event.senderFrame.url)
        )
          throw new Error("无效的聊天请求来源");
        return loopChat.request(action, params);
      });
      ipcMain.handle("plugins:request", async (event, action, params) => {
        if (
          !mainWindow ||
          event.sender !== mainWindow.webContents ||
          event.senderFrame !== mainWindow.webContents.mainFrame ||
          !trustedPage(event.senderFrame.url)
        )
          throw new Error("无效的插件请求来源");
        try {
          return await workbenchPlugins(action, params);
        } catch (cause) {
          // 后端离线是可展示的连接状态，避免轮询在 Electron 终端反复打印异常堆栈。
          return {
            __godePluginError:
              cause instanceof Error ? cause.message : "插件服务未连接",
          };
        }
      });
      ipcMain.handle("skills:request", async (event, action, params) => {
        if (!mainWindow || event.sender !== mainWindow.webContents ||
            event.senderFrame !== mainWindow.webContents.mainFrame || !trustedPage(event.senderFrame.url))
          throw new Error("无效的 Skill 库请求来源");
        try { return await skillLibrary(action, params); }
        catch (cause) { return { __godeSkillError: cause instanceof Error ? cause.message : "Skill 库未连接" }; }
      });
      ipcMain.handle("model-settings:request", async (event, action, params) => {
        if (!mainWindow || event.sender !== mainWindow.webContents ||
            event.senderFrame !== mainWindow.webContents.mainFrame || !trustedPage(event.senderFrame.url))
          throw new Error("无效的模型设置请求来源");
        try { return await modelSettings(action, params); }
        catch (cause) { return { __godeModelError: cause instanceof Error ? cause.message : "模型设置服务未连接" }; }
      });
      createWindow();
      app.on("activate", () => {
        if (!BrowserWindow.getAllWindows().length) createWindow();
        else { mainWindow?.show(); mainWindow?.focus(); }
      });
    })
    .catch((error) => {
      dialog.showErrorBox("Gode Harness 启动失败", error.message);
      app.quit();
    });

app.on("window-all-closed", () => { if (process.platform !== "darwin") app.quit(); });
let backendStopped = false;
app.on("before-quit", (event) => {
  quitting = true;
  leetcodeAccount?.dispose();
  loopChat?.dispose();
  editorBridge?.dispose();
  if (app.isReady()) session.defaultSession.flushStorageData();
  if (packagedBackend && !backendStopped) {
    event.preventDefault();
    void packagedBackend.stop().catch(error => console.error("本地服务关闭失败：", error.message)).finally(() => {
      backendStopped = true;
      app.quit();
    });
  }
});
