import { useEffect, useRef, useState } from "react";
import { Check, ChevronDown, Eye, EyeOff, LoaderCircle, RefreshCw, Unplug, Zap } from "lucide-react";
import type { ModelSettingsDraft, ModelSettingsView } from "../../lib/modelSettings";
import "./model-settings.css";

const defaults: ModelSettingsDraft = {
  endpoint: "", apiKey: "", model: "", maxTokens: 2048, contextWindow: 128000,
  reasoningEffort: "", compactionEnabled: true, maxTokensField: "max_tokens", includeUsage: true, timeoutSeconds: 60,
};

export function ModelSettingsPanel() {
  const [draft, setDraft] = useState(defaults);
  const [saved, setSaved] = useState<ModelSettingsView>();
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [models, setModels] = useState<string[]>([]);
  const [modelFilter, setModelFilter] = useState("");
  const [expanded, setExpanded] = useState(false);
  const [visible, setVisible] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const mounted = useRef(true);
  const menu = useRef<HTMLDivElement>(null);
  const bridge = window.godeDesktop?.modelSettings;

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  useEffect(() => {
    if (!expanded) return;
    const outside = (event: PointerEvent) => { if (!menu.current?.contains(event.target as Node)) setExpanded(false); };
    document.addEventListener("pointerdown", outside);
    return () => document.removeEventListener("pointerdown", outside);
  }, [expanded]);

  function accept(view: ModelSettingsView) {
    setSaved(view);
    const { hasApiKey: _key, configured: _configured, source: _source, ...values } = view;
    setDraft({ ...values, apiKey: "" });
  }
  async function load() {
    setBusy("load"); setError("");
    try {
      if (!bridge) throw new Error("请在桌面应用中打开模型设置");
      const view = await bridge("get");
      if (mounted.current) { accept(view); setLoaded(true); }
    } catch (cause) { if (mounted.current) setError(cause instanceof Error ? cause.message : "读取模型设置失败"); }
    finally { if (mounted.current) setBusy(""); }
  }
  useEffect(() => { void load(); }, []);

  function change<K extends keyof ModelSettingsDraft>(key: K, value: ModelSettingsDraft[K]) {
    setDraft(old => ({ ...old, [key]: value }));
    setNotice(""); setError("");
    if (key === "endpoint") { setModels([]); setExpanded(false); }
  }
  async function execute(action: "models" | "test" | "save") {
    if (!bridge || busy) return;
    setBusy(action); setError(""); setNotice(""); setExpanded(false);
    try {
      if (action === "models") {
        const result = await bridge("models", draft);
        if (!mounted.current) return;
        setModels(result.models); setModelFilter(""); setExpanded(result.models.length > 0);
        setNotice(result.models.length ? `已获取 ${result.models.length} 个模型，请选择或手动填写` : "服务未列出模型，请手动填写模型名");
      } else if (action === "test") {
        const result = await bridge("test", draft);
        if (mounted.current) setNotice(`连接成功 · ${result.model} · ${(result.latencyMs / 1000).toFixed(2)} s`);
      } else {
        const view = await bridge("save", draft);
        if (mounted.current) { accept(view); setNotice("已保存，下一轮对话生效"); }
      }
    } catch (cause) { if (mounted.current) setError(cause instanceof Error ? cause.message : "请求失败，请重试"); }
    finally { if (mounted.current) setBusy(""); }
  }
  const filtered = models.filter(id => id.toLowerCase().includes(modelFilter.toLowerCase()));
  return (
    <section className="model-settings" aria-label="模型配置">
      <div className="model-settings-heading">
        <strong>模型连接</strong>
        <span>{saved?.configured ? <><span className="model-ready-dot" />已配置</> : "未配置"}</span>
      </div>
      {!loaded ? <div className="model-load-state">
        {busy ? <><LoaderCircle className="spinning" size={14} />读取设置…</> : <button onClick={() => void load()}><RefreshCw size={13} />重新连接后端</button>}
      </div> : <>
        <fieldset disabled={Boolean(busy)}>
          <label className="model-field">API 地址
            <input aria-label="API 地址" placeholder="https://api.example.com/v1" value={draft.endpoint}
              autoComplete="off" spellCheck={false} onChange={e => change("endpoint", e.target.value)} />
          </label>
          <p className="model-field-hint">兼容 Chat Completions，支持基础地址或完整 /chat/completions 地址。</p>
          <label className="model-field">API Key
            <span className="model-key-input">
              <input aria-label="API Key" type={visible ? "text" : "password"} autoComplete="off" spellCheck={false}
                value={draft.apiKey} placeholder={saved?.hasApiKey ? "已配置 · 留空沿用，更换地址请重新填写" : "输入 API Key"}
                onChange={e => change("apiKey", e.target.value)} />
              <button type="button" aria-label={visible ? "隐藏 API Key" : "显示 API Key"} onClick={() => setVisible(!visible)}>
                {visible ? <EyeOff size={14} /> : <Eye size={14} />}
              </button>
            </span>
          </label>
          <div className="model-field">模型
            <div className="model-picker-row">
              <div className="model-picker" ref={menu}>
                <div className="model-input-wrap">
                  <input aria-label="模型名称" value={draft.model} placeholder="输入模型名称，或获取后选择" spellCheck={false} autoComplete="off"
                    onChange={e => { change("model", e.target.value); setModelFilter(e.target.value); setExpanded(models.length > 0); }}
                    onKeyDown={e => { if (e.key === "Escape") { e.stopPropagation(); setExpanded(false); } }} />
                  {models.length > 0 && <button type="button" aria-label="选择可用模型" aria-expanded={expanded}
                    onClick={() => { setModelFilter(""); setExpanded(!expanded); }}><ChevronDown size={14} /></button>}
                </div>
                {expanded && <div className="model-options" role="listbox" aria-label="可用模型">
                  {filtered.length ? filtered.map(id => <button key={id} type="button" role="option" aria-selected={draft.model === id}
                    onClick={() => { change("model", id); setExpanded(false); }}><span>{id}</span>{draft.model === id && <Check size={13} />}</button>)
                    : <span className="model-options-empty">无匹配模型，可手动填写</span>}
                </div>}
              </div>
              <button type="button" onClick={() => void execute("models")}>
                {busy === "models" ? <LoaderCircle size={13} className="spinning" /> : <RefreshCw size={13} />}获取模型
              </button>
            </div>
          </div>
          <details className="model-advanced">
            <summary>高级设置</summary>
            <div className="model-advanced-grid">
              <label className="model-field">最大输出 tokens<input aria-label="最大输出 tokens" type="number" min={1} max={2000000}
                value={draft.maxTokens} onChange={e => change("maxTokens", Number(e.target.value))} /></label>
              <label className="model-field">上下文窗口<input aria-label="上下文窗口" type="number" min={1024} max={10000000}
                value={draft.contextWindow} onChange={e => change("contextWindow", Number(e.target.value))} /></label>
              <label className="model-field">思考强度<input aria-label="思考强度" value={draft.reasoningEffort} placeholder="默认不传，如 low / medium / high"
                onChange={e => change("reasoningEffort", e.target.value)} /></label>
              <label className="model-field">响应超时（秒）<input aria-label="响应超时（秒）" type="number" min={5} max={600}
                value={draft.timeoutSeconds} onChange={e => change("timeoutSeconds", Number(e.target.value))} /></label>
              <label className="model-field">输出参数名称<select aria-label="输出参数名称" value={draft.maxTokensField}
                onChange={e => change("maxTokensField", e.target.value)}><option value="max_tokens">max_tokens</option><option value="max_completion_tokens">max_completion_tokens</option></select></label>
              <div className="model-checks">
                <label><input type="checkbox" checked={draft.compactionEnabled} onChange={e => change("compactionEnabled", e.target.checked)} />自动压缩上下文</label>
                <label><input type="checkbox" checked={draft.includeUsage} onChange={e => change("includeUsage", e.target.checked)} />请求流式用量统计</label>
              </div>
            </div>
          </details>
          <div className="model-settings-actions">
            <button type="button" onClick={() => void execute("test")}>
              {busy === "test" ? <LoaderCircle size={13} className="spinning" /> : <Zap size={13} />}测试连接
            </button>
            <button type="button" className="model-save" onClick={() => void execute("save")}>
              {busy === "save" && <LoaderCircle size={13} className="spinning" />}保存配置
            </button>
          </div>
        </fieldset>
        <p className="model-storage-hint">配置仅保存在本机，保存后无需重启后端。测试连接会发送一次简短请求。</p>
      </>}
      {error && <div className="model-feedback error" role="alert"><Unplug size={14} /><span>{error}</span></div>}
      {notice && <div className="model-feedback success" role="status"><Check size={14} /><span>{notice}</span></div>}
    </section>
  );
}
