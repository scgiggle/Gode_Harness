import { useCallback, useEffect, useRef, useState } from "react";
import { ExternalLink, LoaderCircle, Play, RefreshCw } from "lucide-react";
import { solutionError, type SolutionVideoInfo } from "../../lib/useProblemSolutions";
import type { SolutionVideoReference } from "../../lib/solutions/media";

const playerOrigin = "gode://leetcode-video";
export function SolutionVideo({ reference, title, originalUrl, article, active }: {
  reference: SolutionVideoReference;
  title: string;
  originalUrl: string;
  article: { problemSlug: string; slug: string };
  active: boolean;
}) {
  const [info, setInfo] = useState<SolutionVideoInfo>();
  const [requested, setRequested] = useState(false);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [channel, setChannel] = useState(() => crypto.randomUUID());
  const frame = useRef<HTMLIFrameElement>(null), native = useRef<HTMLVideoElement>(null);
  const mounted = useRef(false), busy = useRef(false), generation = useRef(0);
  const visible = useRef(active);
  visible.current = active;
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; generation.current++; };
  }, []);
  const load = useCallback(async () => {
    if (busy.current) return;
    busy.current = true;
    const epoch = ++generation.current;
    setError(""); setInfo(undefined); setChannel(crypto.randomUUID());
    if (reference.src) { setRequested(true); busy.current = false; return; }
    const uuid = reference.uuid;
    if (!uuid) { busy.current = false; return; }
    setLoading(true);
    try {
      const bridge = window.godeDesktop?.leetcodeSolutions;
      if (!bridge) throw new Error("请完全退出并重启桌面应用，加载视频接口");
      const result = await bridge("video", { ...article, uuid });
      if (!mounted.current || epoch !== generation.current) return;
      if (result.uuid !== uuid || result.problemSlug !== article.problemSlug || result.slug !== article.slug)
        throw new Error("视频与当前题解不匹配，请重新打开题解");
      setInfo(result); setRequested(true);
    } catch (cause) {
      if (mounted.current && epoch === generation.current) { setError(solutionError(cause)); setLoading(false); }
    } finally { if (epoch === generation.current) busy.current = false; }
  }, [article.problemSlug, article.slug, reference.src, reference.uuid]);
  const initialize = useCallback(() => {
    if (info) frame.current?.contentWindow?.postMessage({ type: "gode-video-init", channel, config: info, active: visible.current }, playerOrigin);
  }, [info, channel]);
  useEffect(() => {
    if (!info) return;
    const timer = setTimeout(() => { setLoading(false); setError("播放器加载超时，请重试或查看原文"); }, 35000);
    const receive = (event: MessageEvent) => {
      if (event.source !== frame.current?.contentWindow || event.origin !== playerOrigin || event.data?.channel !== channel) return;
      if (event.data.type === "gode-video-frame-ready") initialize();
      if (event.data.type === "gode-video-status") {
        if (["ready", "playing", "paused"].includes(event.data.status)) { clearTimeout(timer); setLoading(false); }
        if (event.data.status === "error") { clearTimeout(timer); setLoading(false); setError("视频播放失败，请重试；若仍失败，可在力扣原文观看"); }
      }
    };
    window.addEventListener("message", receive);
    return () => { clearTimeout(timer); window.removeEventListener("message", receive); };
  }, [info, channel, initialize]);
  useEffect(() => {
    frame.current?.contentWindow?.postMessage({ type: "gode-video-visibility", channel, active }, playerOrigin);
    if (!active) native.current?.pause();
  }, [active, channel]);
  return <span className="solution-video" role="group" aria-label="题解视频">
    {requested && !error ? reference.src ? <video className="solution-native-video" ref={native}
      src={reference.src} controls playsInline preload="none"
      onError={() => setError("视频暂时无法播放，请重试或在原文观看")}
      onPlay={() => { if (!visible.current) native.current?.pause(); }} />
      : info && <iframe ref={frame} className="solution-video-frame" title={title || "力扣题解视频"}
        src={`${playerOrigin}/index.html?channel=${channel}`} onLoad={initialize}
        sandbox="allow-scripts allow-same-origin allow-presentation" allow="autoplay; fullscreen; picture-in-picture" allowFullScreen
        style={{ aspectRatio: `${info.width} / ${info.height}` }} />
      : <button className="solution-video-load" onClick={() => void load()} disabled={loading} aria-label={error ? "重试加载题解视频" : "加载题解视频"}>
        <span className="solution-video-play">{loading ? <LoaderCircle size={20} className="submission-spinner" /> : error ? <RefreshCw size={18} /> : <Play size={17} fill="currentColor" />}</span>
        <span><strong>{error ? "重新加载" : "视频题解"}</strong><small>{title || "点击加载播放器"}</small></span>
      </button>}
    <span className="solution-video-footer">
      <span role={error ? "alert" : loading ? "status" : undefined}>{error || (loading ? "正在加载视频…" : "")}</span>
      <a href={originalUrl} target="_blank" rel="noreferrer">力扣原文<ExternalLink size={12} /></a>
    </span>
  </span>;
}
