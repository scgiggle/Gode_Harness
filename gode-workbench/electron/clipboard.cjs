// 只允许工作台主页面写入文本，不向网页或插件开放剪贴板读取权限。
function createClipboardWriter({ clipboard, getWindow, trustedPage }) {
  return (event, text) => {
    const window = getWindow();
    if (!window || window.isDestroyed() ||
        event.sender !== window.webContents ||
        !event.senderFrame ||
        event.senderFrame !== window.webContents.mainFrame ||
        !trustedPage(event.senderFrame.url)) {
      throw new Error("无效的复制请求来源");
    }
    if (typeof text !== "string" || text.length > 4 * 1024 * 1024) {
      throw new Error("复制内容必须是文本且不能超过 4M 字符");
    }
    clipboard.writeText(text);
  };
}

module.exports = { createClipboardWriter };
