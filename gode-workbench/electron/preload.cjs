const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld(
  "godeDesktop",
  Object.freeze({
    isDesktop: true,
    platform: process.platform,
    writeClipboard: (text) => ipcRenderer.invoke("clipboard:write-text", text),
    learningCoach: async (action, params) => {
      const result = await ipcRenderer.invoke("learning:coach", action, params);
      if (typeof result?.__godeLearningError === "string") throw new Error(result.__godeLearningError);
      return result;
    },
    modelSettings: async (action, params) => {
      const result = await ipcRenderer.invoke("model-settings:request", action, params);
      if (typeof result?.__godeModelError === "string") throw new Error(result.__godeModelError);
      return result;
    },
    editorReply: (reply) => ipcRenderer.invoke("editor:reply", reply),
    onEditorRequest: (listener) => {
      if (typeof listener !== "function") return () => {};
      const receive = (_event, frame) => listener(frame);
      ipcRenderer.on("editor:request", receive);
      return () => ipcRenderer.removeListener("editor:request", receive);
    },
    skills: async (action, params) => {
      const result = await ipcRenderer.invoke("skills:request", action, params);
      if (typeof result?.__godeSkillError === "string") throw new Error(result.__godeSkillError);
      return result;
    },
    plugins: async (action, params) => {
      const result = await ipcRenderer.invoke(
        "plugins:request",
        action,
        params,
      );
      if (typeof result?.__godePluginError === "string")
        throw new Error(result.__godePluginError);
      return result;
    },
    chat: (action, params) =>
      ipcRenderer.invoke("chat:request", action, params),
    onChatEvent: (listener) => {
      if (typeof listener !== "function") return () => {};
      const receive = (_event, frame) => listener(frame);
      ipcRenderer.on("chat:event", receive);
      return () => ipcRenderer.removeListener("chat:event", receive);
    },
    catalog: (action, params) =>
      ipcRenderer.invoke("catalog:request", action, params),
    leetcodeAccount: (action) => ipcRenderer.invoke("leetcode:account", action),
    leetcodeSubmission: (action, params) =>
      ipcRenderer.invoke("leetcode:submission", action, params),
    leetcodeNotes: (action, params) => ipcRenderer.invoke("leetcode:notes", action, params),
    leetcodeFavorites: (action, params) => ipcRenderer.invoke("leetcode:favorites", action, params),
    mistakeBook: (action, params) => ipcRenderer.invoke("learning:mistakes", action, params),
    onLearningChanged: (listener) => {
      if (typeof listener !== "function") return () => {};
      const receive = (_event, value) => listener(value);
      ipcRenderer.on("learning:changed", receive);
      return () => ipcRenderer.removeListener("learning:changed", receive);
    },
    leetcodeSolutions: (action, params) =>
      ipcRenderer.invoke("leetcode:solutions", action, params),
    onLeetcodeAccount: (listener) => {
      if (typeof listener !== "function") return () => {};
      const receive = (_event, state) => listener(state);
      ipcRenderer.on("leetcode:account-changed", receive);
      return () =>
        ipcRenderer.removeListener("leetcode:account-changed", receive);
    },
    setTheme: (theme) => {
      if (theme === "dark" || theme === "light")
        ipcRenderer.send("desktop:theme", theme);
    },
  }),
);
