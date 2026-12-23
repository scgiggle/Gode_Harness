import { LogIn, LogOut, RefreshCw, UserRound } from "lucide-react";
import { useEffect, useState } from "react";
import type { LeetcodeAccount } from "../lib/useLeetcodeAccount";

export function LeetcodeAccountPanel({
  account,
}: {
  account: LeetcodeAccount;
}) {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    setNow(Date.now());
    if (account.cooldownUntil && account.cooldownUntil > Date.now()) {
      const timer = setTimeout(
        () => setNow(Date.now()),
        account.cooldownUntil - Date.now() + 100,
      );
      return () => clearTimeout(timer);
    }
  }, [account.cooldownUntil]);
  const cooling = (account.cooldownUntil || 0) > now;
  const needsFullSync = Boolean(account.fullSyncRequired || account.error.includes("请使用完整同步校准"));
  const accepted = account.progress.filter((p) => p.status === "ac").length;
  const attempted = account.progress.filter((p) => p.status === "notac").length;
  return (
    <section className="leetcode-account" aria-label="力扣账号">
      <div className="account-heading">
        <span className="account-avatar">
          <UserRound size={20} />
        </span>
        <div className="account-identity">
          <strong>{account.user?.username || "力扣账号"}</strong>
          <small>
            {!account.supported
              ? "请在桌面应用中连接"
              : account.user
                ? account.verified
                  ? "已连接力扣中国站"
                  : "暂未验证连接"
                : "登录后同步做题状态"}
          </small>
        </div>
        {account.user ? (
          <>
            {(!account.verified || account.error) && (
              <button
                className="account-connect"
                disabled={account.busy}
                onClick={() => void account.login()}
              >
                <LogIn size={14} />
                验证登录
              </button>
            )}
            <button
              className="icon-button"
              aria-label="退出力扣账号"
              data-tooltip="退出力扣账号"
              disabled={account.busy}
              onClick={() => void account.logout()}
            >
              <LogOut size={16} />
            </button>
          </>
        ) : (
          <button
            className="account-connect"
            disabled={!account.supported || account.busy}
            onClick={() => void account.login()}
          >
            <LogIn size={14} />
            {account.loginOpen ? "打开登录窗口" : "登录力扣"}
          </button>
        )}
      </div>
      {account.user && (
        <>
          <div className="account-statistics">
            <span>
              <b>{accepted}</b> 已通过
            </span>
            <span>
              <b>{attempted}</b> 已尝试
            </span>
            <button
              className="account-sync"
              disabled={account.busy || account.syncing || cooling}
              onClick={() => void account.sync()}
            >
              <RefreshCw
                size={13}
                className={account.syncing ? "sync-spinning" : ""}
              />
              {account.syncing
                ? "同步中"
                : cooling
                  ? "已暂停"
                  : account.updatedAt ? "快速同步" : "首次同步"}
            </button>
          </div>
          <p className="account-caption" role="status">
            {cooling
              ? `已暂停，${new Date(account.cooldownUntil!).toLocaleTimeString()} 后可继续`
              : account.syncing
                ? account.syncMode === "recent"
                  ? `检查最近提交 · ${account.fetched} 条`
                  : `同步中 · ${account.fetched} / ${account.total || "…"} 题`
                : account.resumeAvailable
                  ? `已暂停 · ${account.fetched} / ${account.total} 题`
                  : account.updatedAt
                    ? `上次同步 ${new Date(account.updatedAt).toLocaleString("zh-CN", {
                        year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hour12: false,
                      })}`
                    : "尚未同步"}
            {!needsFullSync && <button
              className="account-confirm"
              disabled={account.busy || account.syncing || cooling}
              onClick={() => void account.syncFull()}
              title={account.fullUpdatedAt ? `上次完整同步：${new Date(account.fullUpdatedAt).toLocaleString()}` : "读取全部题目的官方做题状态"}
            >
              {account.resumeAvailable ? "继续同步" : "完整同步"}
            </button>}
          </p>
        </>
      )}
      {account.loginOpen && (
        <p className="account-caption" role="status">
          请在力扣官方窗口完成登录，成功后自动同步。
          <button
            className="account-confirm"
            disabled={account.busy}
            onClick={() => void account.confirmLogin()}
          >
            检查登录状态
          </button>
        </p>
      )}
      {account.error && (
        <p className="account-error" role="alert" title={account.error}>
          {needsFullSync ? "快速同步未完成，原进度已保留。" : account.error}
          <button
            onClick={() =>
              void (account.user
                ? needsFullSync || account.resumeAvailable ? account.syncFull() : account.sync()
                : account.login())
            }
            disabled={account.busy || account.syncing || cooling}
          >
            {needsFullSync ? "完整同步" : account.resumeAvailable ? "继续同步" : "重试"}
          </button>
        </p>
      )}
      {!account.user && <p className="account-caption">登录状态保存在本机。</p>}
    </section>
  );
}
