const { randomBytes } = require("node:crypto");

// 与力扣网页使用相同的播放器。远程 SDK 仅在独立来源 iframe 中运行，不能访问工作台或 IPC。
function videoPlayerDocument() {
  const nonce = randomBytes(18).toString("base64");
  const csp = [
    // 官方 SDK 内部使用动态函数；该权限仅属于无 IPC 的独立视频来源。
    "default-src 'none'", `script-src 'nonce-${nonce}' 'unsafe-eval' https://g.alicdn.com`,
    "style-src 'unsafe-inline' https://g.alicdn.com", "img-src https: data: blob:",
    "media-src https: blob:", "connect-src https:", "font-src https: data:",
    "worker-src blob:", "object-src 'none'", "base-uri 'none'", "form-action 'none'",
    "frame-ancestors gode://workbench",
  ].join("; ");
  return { csp, html: `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="https://g.alicdn.com/de/prismplayer/2.9.3/skins/default/aliplayer-min.css">
<style>html,body{margin:0;width:100%;height:100%;overflow:hidden;background:#101216;color:#fff;font:13px system-ui}#player{width:100%!important;height:100%!important}#notice{position:absolute;inset:0;z-index:100;display:grid;place-content:center;text-align:center;padding:24px;background:#101216e6;font:13px/1.5 system-ui}.prism-player .prism-controlbar{z-index:20}</style>
</head><body><div id="player"></div><div id="notice">正在加载播放器…</div>
<script nonce="${nonce}">
(() => {
  const parentOrigin = "gode://workbench";
  const channel = new URLSearchParams(location.search).get("channel");
  if (!/^[0-9a-f-]{36}$/.test(channel || "")) return;
  let player, started = false, sdkReady = false, config, paused = false, closed = false;
  const notice = document.getElementById("notice");
  const send = (status) => parent.postMessage({type:"gode-video-status",channel,status}, parentOrigin);
  const fail = () => {
    if (closed) return;
    clearTimeout(timer);
    notice.textContent = "视频加载失败，请重试或查看原文";
    send("error");
  };
  const timer = setTimeout(fail, 30000);
  const ready = () => {
    clearTimeout(timer); notice.hidden = true; notice.style.display = "none";
    if (paused) player?.pause();
    send("ready");
  };
  function start() {
    if (started || !sdkReady || !config || closed) return;
    started = true;
    try {
      player = new window.Aliplayer({
        id:"player",vid:config.videoId,playauth:config.playAuth,encryptType:1,
        cover:config.coverUrl || "",width:"100%",height:"100%",autoplay:false,
        preload:true,playsinline:true,isLive:false,keyShortCuts:true,trackLog:false,
      }, ready);
      player.on("ready", ready);
      player.on("error", fail);
      player.on("play", () => {
        if (paused || document.hidden) { player.pause(); return; }
        send("playing");
      });
      player.on("pause", () => send("paused"));
    } catch { fail(); }
  }
  addEventListener("message", event => {
    if (event.source !== parent || event.origin !== parentOrigin || event.data?.channel !== channel) return;
    const data = event.data;
    if (data.type === "gode-video-init" && !config && data.config &&
      /^[a-zA-Z0-9_-]{1,128}$/.test(data.config.videoId || "") &&
      typeof data.config.playAuth === "string" && data.config.playAuth.length > 0 && data.config.playAuth.length <= 50000) {
      config = {videoId:data.config.videoId,playAuth:data.config.playAuth,
        coverUrl:typeof data.config.coverUrl === "string" && data.config.coverUrl.startsWith("https://") ? data.config.coverUrl : ""};
      paused = data.active === false;
      start();
    } else if (data.type === "gode-video-visibility") {
      paused = !data.active;
      if (paused) player?.pause();
    }
  });
  document.addEventListener("visibilitychange", () => { if (document.hidden) player?.pause(); });
  addEventListener("pagehide", () => { closed = true; clearTimeout(timer); player?.dispose(); player = undefined; config = undefined; });
  const sdk = document.createElement("script");
  sdk.src = "https://g.alicdn.com/de/prismplayer/2.9.3/aliplayer-min.js";
  sdk.onload = () => { sdkReady = true; start(); };
  sdk.onerror = fail;
  document.head.appendChild(sdk);
  parent.postMessage({type:"gode-video-frame-ready",channel}, parentOrigin);
})();
</script></body></html>` };
}
module.exports = { videoPlayerDocument };
