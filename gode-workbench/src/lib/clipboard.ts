/** 桌面端使用原生剪贴板；浏览器预览使用网页剪贴板接口。 */
export async function copyText(text: string): Promise<void> {
  if (typeof window.godeDesktop?.writeClipboard === "function") {
    await window.godeDesktop.writeClipboard(text);
    return;
  }
  if (!navigator.clipboard?.writeText) {
    throw new Error("当前环境不支持复制，请手动选择文本复制");
  }
  await navigator.clipboard.writeText(text);
}
