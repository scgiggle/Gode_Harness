const { randomBytes } = require("node:crypto");

/** 所有插件操作经主进程认证转发，iframe 不持有此桥接。 */
function createWorkbenchPlugins(resolveConnection) {
  return async function request(action, params = {}) {
    if (
      !["list", "get", "enable", "disable", "remove", "report"].includes(action)
    )
      throw new Error("不支持的插件操作");
    if (
      action !== "list" &&
      (typeof params.id !== "string" ||
        !/^[a-z][a-z0-9-]{0,63}$/.test(params.id))
    )
      throw new Error("插件 ID 格式错误");
    if (JSON.stringify(params).length > 4000) throw new Error("插件参数过长");
    const connection = await resolveConnection();
    const response = await fetch(
      `http://127.0.0.1:${connection.chatPort}/api/chat/plugins/${action}`,
      {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: "Bearer " + connection.token,
        },
        body: JSON.stringify(params),
        signal: AbortSignal.timeout(15000),
      },
    );
    const result = await response.json();
    if (!response.ok)
      throw new Error(result.error || "插件服务未连接，请重新启动应用或检查后端连接");
    return result;
  };
}

/** 独立源 + sandbox 的插件页面；源码从 JSON 字符串进入 bootstrap，不拼成 HTML。 */
function pluginDocument(plugin) {
  const nonce = randomBytes(18).toString("base64");
  const data = JSON.stringify(plugin).replaceAll("<", "\\u003c");
  const csp = `default-src 'none'; script-src 'nonce-${nonce}' blob:; style-src 'unsafe-inline'; img-src data:; connect-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'`;
  const bootstrap = `
    const plugin=${data}, bundle=plugin.bundle, cleanups=[], requests=new Map();
    let initialized=false, disposed=false, nextRequest=0;
    const send=(type,extra={})=>parent.postMessage({channel:'gode-plugin',id:bundle.id,revision:plugin.revision,type,...extra},'*');
    const fail=e=>send('failed',{error:String(e?.message||e).slice(0,1000)});
    window.addEventListener('error',e=>fail(e.error||e.message));
    window.addEventListener('unhandledrejection',e=>fail(e.reason));
    function theme(values,mode){ document.documentElement.dataset.theme=mode;for(const [k,v] of Object.entries(values||{}))document.documentElement.style.setProperty(k,v);window.dispatchEvent(new Event('gode:theme')); }
    async function dispose(){if(disposed)return;disposed=true;for(const cleanup of cleanups.reverse()){try{await cleanup()}catch{}}send('disposed');}
    window.addEventListener('pagehide',()=>void dispose());
    window.addEventListener('message',e=>{
      const m=e.data;if(e.source!==parent||m?.channel!=='gode-host'||m.id!==bundle.id||m.revision!==plugin.revision)return;
      if(m.type==='dispose'){void dispose();return;}
      if(m.type==='theme'){theme(m.values,m.mode);return;}
      if(m.type==='state-result'){const p=requests.get(m.requestId);if(p){requests.delete(m.requestId);m.error?p.reject(new Error(m.error)):p.resolve();}return;}
      if(m.type!=='init'||initialized)return;initialized=true;theme(m.values,m.mode);
      let state=m.state;
      window.gode=Object.freeze({
        get state(){return state},
        setState(value){return new Promise((resolve,reject)=>{try{const encoded=JSON.stringify(value);if(!encoded||encoded.length>32768)throw new Error('插件状态需为32768字符以内的JSON');const requestId=++nextRequest;requests.set(requestId,{resolve:()=>{state=JSON.parse(encoded);resolve()},reject});send('state',{requestId,value:JSON.parse(encoded)});}catch(e){reject(e)}})},
        onDispose(fn){if(typeof fn!=='function')throw new Error('onDispose需要函数');cleanups.push(fn)}
      });
      document.title=bundle.title;
      const style=document.createElement('style');style.textContent=bundle.css;document.head.append(style);
      document.querySelector('#plugin-root').innerHTML=bundle.html;
      const source='(async function(){const gode=window.gode;\\n'+bundle.javascript+'\\n})().then(()=>parent.postMessage({channel:"gode-plugin",type:"active",id:'+JSON.stringify(bundle.id)+',revision:'+JSON.stringify(plugin.revision)+'},"*")).catch(e=>window.dispatchEvent(new ErrorEvent("error",{error:e,message:String(e)})));';
      const url=URL.createObjectURL(new Blob([source],{type:'text/javascript'}));
      const script=document.createElement('script');script.src=url;script.onerror=()=>{URL.revokeObjectURL(url);fail('插件脚本加载或语法错误')};script.onload=()=>URL.revokeObjectURL(url);document.body.append(script);
    });
    send('boot');
  `;
  return {
    csp,
    html: `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>html{color-scheme:light}html[data-theme=dark]{color-scheme:dark}*{box-sizing:border-box}body{margin:0;padding:10px;background:var(--bg,#fff);color:var(--text,#20242b);font:12px/1.5 system-ui,sans-serif}button,input,select,textarea{font:inherit;color:inherit}button{cursor:pointer;border:1px solid var(--border,#ddd);border-radius:5px;background:var(--bg,#fff)}button:disabled{opacity:.5;cursor:default}a{color:var(--accent,#1672c4)}</style></head><body><div id="plugin-root"></div><script nonce="${nonce}">${bootstrap}</script></body></html>`,
  };
}

module.exports = { createWorkbenchPlugins, pluginDocument };
