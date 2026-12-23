import { useLayoutEffect, useRef, type WheelEvent } from "react";

/** 只有停留在底部时跟随输出；上翻阅读后，由用户滚回底部恢复跟随。 */
export function useChatScroll(sessionId: string, loading: boolean) {
  const viewport = useRef<HTMLDivElement>(null);
  const content = useRef<HTMLDivElement>(null);
  const following = useRef(true);
  const positionedSession = useRef("");

  function scrollToBottom() {
    const node = viewport.current;
    if (node) node.scrollTop = node.scrollHeight;
  }

  useLayoutEffect(() => {
    if (loading || !sessionId || !viewport.current) return;
    if (positionedSession.current !== sessionId) {
      following.current = true;
      positionedSession.current = sessionId;
    }
    // 在绘制前处理流式文本更新，避免先落后一帧再跳到底部。
    if (following.current) scrollToBottom();
  });

  useLayoutEffect(() => {
    if (loading || !sessionId || !viewport.current || !content.current) return;
    let frame = 0;
    const observer = new ResizeObserver(() => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(() => {
        // 图片加载、工具卡片展开、输入框或窗口尺寸变化也可能改变滚动范围。
        if (following.current) scrollToBottom();
      });
    });
    observer.observe(viewport.current);
    observer.observe(content.current);
    return () => { observer.disconnect(); cancelAnimationFrame(frame); };
  }, [sessionId, loading]);

  function onScroll() {
    const node = viewport.current;
    if (node) following.current = node.scrollHeight - node.clientHeight - node.scrollTop <= 1;
  }

  function onWheel(event: WheelEvent<HTMLDivElement>) {
    const node = viewport.current;
    // 先让出滚动控制，再等待浏览器实际滚动，避免下一段输出抢在滚动事件前拉回。
    if (event.deltaY < 0 && node && node.scrollHeight > node.clientHeight) following.current = false;
  }

  return { viewport, content, onScroll, onWheel };
}
