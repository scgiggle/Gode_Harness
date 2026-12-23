import { useState } from "react";
import { ArrowLeft, ChevronDown, ChevronRight, CornerDownRight, LoaderCircle, Power, RefreshCw, ScrollText, Search, Trash2 } from "lucide-react";
import { useSkillLibrary } from "../../lib/skills/useSkillLibrary";
import { MarkdownMessage } from "../MarkdownMessage";
import "./skill-library.css";

export function SkillLibrary({ onUse }: { onUse: (name: string) => void }) {
  const library = useSkillLibrary();
  const [query, setQuery] = useState("");
  const [collapsed, setCollapsed] = useState<Record<string, boolean>>({});
  const [confirmDelete, setConfirmDelete] = useState<string | null>(null);
  const blocked = library.busy || library.loading;
  function actions(skill: (typeof library.skills)[number]) {
    return <div className="skill-library-actions">
      <span className={skill.enabled === false ? "library-item-status" : undefined}>{skill.enabled === false ? "已停用" : ""}</span>
      <button className="icon-button" aria-label={`${skill.enabled === false ? "启用" : "停用"} Skill：${skill.name}`}
        data-tooltip={skill.enabled === false ? "启用" : "停用"} disabled={blocked}
        onClick={() => void library.change(skill.enabled === false ? "enable" : "disable", skill.name)}><Power size={13} /></button>
      {skill.deletable && <button className="icon-button" aria-label={`删除 Skill：${skill.name}`} data-tooltip="删除" disabled={blocked}
        onClick={() => setConfirmDelete(skill.name)}><Trash2 size={13} /></button>}
    </div>;
  }
  const search = query.trim().toLocaleLowerCase();
  const visible = library.skills.filter(skill => `${skill.name} ${skill.description}`.toLocaleLowerCase().includes(search));
  const groups = [
    { id: "local", title: "本地", skills: visible.filter(skill => skill.provider === "local") },
    { id: "bundled", title: "内置", skills: visible.filter(skill => skill.provider === "bundled") },
    { id: "other", title: "其他来源", skills: visible.filter(skill => !["local", "bundled"].includes(skill.provider)) },
  ];
  const detail = library.detail?.summary.name === library.selected ? library.detail : undefined;
  return (
    <section className="skill-library" aria-label="Skill 库">
      <div className="skill-library-heading sidebar-panel-heading">
        {library.selected ? <button className="icon-button" aria-label="返回 Skill 列表" data-tooltip="返回列表" onClick={() => library.open(null)}><ArrowLeft size={15} /></button> : null}
        <span className="sidebar-panel-title"><ScrollText size={15} /><strong>{library.selected ? "Skill 详情" : "Skill 库"}</strong></span>
        <button className="icon-button skill-library-refresh" aria-label="刷新 Skill" data-tooltip="刷新 Skill" disabled={blocked} onClick={() => void library.refresh()}>
          <RefreshCw size={14} className={library.loading ? "tool-activity-spinner" : undefined} />
        </button>
      </div>
      {library.error && <p className="skill-library-error" role="alert">{library.error}</p>}
      {confirmDelete && <div className="skill-delete-confirm" role="group" aria-label="确认删除 Skill">
        <p>删除 {confirmDelete}？本地文件将移入回收目录，不再参与加载。</p>
        <div><button disabled={library.busy} onClick={() => setConfirmDelete(null)}>取消</button>
          <button disabled={blocked} onClick={async () => { if (await library.change("remove", confirmDelete)) setConfirmDelete(null); }}>删除</button></div>
      </div>}
      {!library.complete && !library.error && <p className="skill-library-notice" role="status">部分来源未加载，可刷新重试。</p>}
      {library.selected ? (
        <div className="skill-library-detail" aria-busy={library.detailLoading}>
          {library.detailLoading && !detail && <div className="skill-library-empty" role="status"><LoaderCircle size={15} className="tool-activity-spinner" />加载中</div>}
          {library.detailError && <p className="skill-library-error" role="alert">{library.detailError}</p>}
          {detail && <>
            <div className="skill-detail-header">
              <span className="skill-library-artwork"><ScrollText size={25} strokeWidth={1.5} /></span>
              <h2>{detail.summary.name}</h2>
              <span className="skill-source">{detail.summary.provider === "local" ? "本地" : detail.summary.provider === "bundled" ? "内置" : detail.summary.provider}</span>
            </div>
            <p className="skill-detail-description">{detail.summary.description}</p>
            {actions(detail.summary)}
            <button className="skill-use-button" disabled={detail.summary.enabled === false || !detail.summary.userInvocable || library.detailLoading || blocked || Boolean(library.error)}
              onClick={() => onUse(detail.summary.name)}><CornerDownRight size={14} />在对话中使用</button>
            {!detail.summary.userInvocable && <p className="skill-library-notice">{detail.summary.modelInvocable ? "仅支持模型自动调用" : "此 Skill 已禁止调用"}</p>}
            {detail.summary.userInvocable && !detail.summary.modelInvocable && <p className="skill-library-notice">仅支持显式调用</p>}
            <div className="skill-detail-content"><MarkdownMessage text={detail.content} /></div>
          </>}
        </div>
      ) : <>
        <label className="explorer-search skill-library-search"><Search size={14} aria-hidden="true" />
          <input aria-label="搜索 Skill" placeholder="搜索 Skill…" value={query} onChange={event => setQuery(event.target.value)} />
        </label>
        <div className="skill-library-list" aria-busy={library.loading}>
          {library.loading && !library.skills.length && <div className="skill-library-empty" role="status"><LoaderCircle size={15} className="tool-activity-spinner" />加载中</div>}
          {groups.filter(group => group.id !== "other" || group.skills.length).map(group => (
            <div className="skill-library-section" key={group.id}>
              <button className="skill-library-group" aria-expanded={!collapsed[group.id]} onClick={() => setCollapsed(old => ({ ...old, [group.id]: !old[group.id] }))}>
                {collapsed[group.id] ? <ChevronRight size={13} /> : <ChevronDown size={13} />}<span>{group.title}</span><small>{group.skills.length}</small>
              </button>
              {!collapsed[group.id] && <div>
                {group.skills.map(skill => <div className="skill-library-item" key={skill.name} data-skill-name={skill.name} data-enabled={skill.enabled !== false}>
                  <button className="skill-library-open"
                  aria-label={`查看 Skill：${skill.name}`} onClick={() => library.open(skill.name)}>
                  <span className="skill-library-artwork" aria-hidden="true"><ScrollText size={24} strokeWidth={1.5} /></span>
                  <span className="skill-library-meta"><strong title={skill.name}>{skill.name}</strong><span className="skill-library-description" title={skill.description}>{skill.description}</span>
                    {(!skill.modelInvocable || !skill.userInvocable) && <small>{skill.modelInvocable ? "自动调用" : skill.userInvocable ? "显式调用" : "不可调用"}</small>}
                  </span>
                  </button>
                  {actions(skill)}
                </div>)}
                {!group.skills.length && !library.loading && !library.error && <p className="skill-library-empty">{search ? "无匹配项" : `暂无${group.title} Skill`}</p>}
              </div>}
            </div>
          ))}
        </div>
      </>}
    </section>
  );
}
