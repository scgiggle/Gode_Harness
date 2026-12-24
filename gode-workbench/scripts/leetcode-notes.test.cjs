const { test } = require("node:test");
const assert = require("node:assert/strict");
const { createLeetcodeNotes } = require("../electron/leetcode-notes.cjs");
const params = { accountSlug: "alice", problemSlug: "two-sum" };
const rawNote = (changes = {}) => ({ id: "bm90ZTox", content: "原来的笔记", summary: "原来的笔记",
  targetId: "1001", noteType: "COMMON_QUESTION", updatedAt: "2026-11-10T01:00:00Z", ...changes });
function fixture(options = {}) {
  const requests = []; let owner = { slug: "alice", generation: 1 }, rows = [rawNote()], responder, csrf = "private-csrf";
  const service = createLeetcodeNotes({
    ...options,
    currentAccount: () => owner,
    verifyAccount: async () => { if (!owner) throw new Error("请先登录力扣账号"); return { ...owner }; },
    confirmAccount: async () => {},
    accountSession: {
      cookies: { get: async () => csrf ? [{ value: csrf }] : [] },
      fetch: async (url, options) => {
        const body = JSON.parse(options.body); requests.push({ ...body, url, options });
        if (responder) { const response = await responder(body, options); if (response) return response; }
        const { query, variables: v } = body;
        if (query.includes("workbenchNoteQuestion")) return Response.json({ data: { question: { questionId: "1001", titleSlug: v.slug } } });
        if (query.includes("workbenchNotes(")) return Response.json({ data: { noteOneTargetCommonNote: { count: rows.length, userNotes: rows.slice(v.skip, v.skip + 20) } } });
        if (query.includes("workbenchNoteDelete(")) {
          rows = rows.filter(note => note.id !== v.noteId);
          return Response.json({ data: { noteDeleteUserNote: { ok: true } } });
        }
        const note = rawNote({ id: v.noteId || "bm90ZToy", content: v.content, summary: v.summary, updatedAt: "2026-11-10T02:00:00Z" });
        return Response.json({ data: { [v.noteId ? "noteUpdateUserNote" : "noteCreateCommonNote"]: { ok: true, note } } });
      },
    },
  });
  return { service, requests, rows: value => { rows = value; }, owner: value => { owner = value; },
    respond: value => { responder = value; }, csrf: value => { csrf = value; },
    open: () => service.request("list", params) };
}
test("笔记用服务器 questionId 查询，返回版本且不泄露 Cookie", async () => {
  const f = fixture(), page = await f.open();
  assert.equal(page.rows[0].content, "原来的笔记"); assert.match(page.rows[0].version, /^[a-f0-9]{64}$/);
  assert.deepEqual(f.requests[1].variables, { targetId: "1001", skip: 0 });
  assert.equal(page.hasMore, false); assert.equal(page.nextOffset, 1);
  assert.ok(!JSON.stringify(page).includes("private-csrf"));
  assert.equal(f.requests[1].url, "https://leetcode.cn/graphql/"); f.service.dispose();
});

test("删除先核对真实题目和版本，只发送固定删除 mutation，重试不重复写入", async () => {
  const f = fixture(), note = (await f.open()).rows[0];
  const args = { ...params, noteId: note.id, baseVersion: note.version };
  assert.equal((await f.service.request("delete", args)).status, "deleted");
  assert.equal((await f.open()).rows.length, 0);
  assert.equal((await f.service.request("delete", args)).status, "deleted");
  const mutations = f.requests.filter(r => r.query.startsWith("mutation"));
  assert.equal(mutations.length, 1);
  assert.ok(mutations[0].query.includes("noteDeleteUserNote"));
  assert.deepEqual(mutations[0].variables, { noteId: note.id });
  assert.equal(mutations[0].options.headers["x-csrftoken"], "private-csrf");
  f.service.dispose();
});

test("删除拒绝未读取、跨账号和非法版本；云端变化时不删除", async () => {
  const f = fixture(), args = { ...params, noteId: "bm90ZTox", baseVersion: "a".repeat(64) };
  await assert.rejects(f.service.request("delete", args), /先读取/);
  await assert.rejects(f.service.request("delete", { ...args, baseVersion: "bad" }), /参数/);
  await assert.rejects(f.service.request("delete", { ...args, accountSlug: "bob" }), /账号/);
  const note = (await f.open()).rows[0];
  f.rows([rawNote({ content: "其他设备的新内容" })]);
  const conflict = await f.service.request("delete", { ...args, baseVersion: note.version });
  assert.equal(conflict.status, "conflict"); assert.equal(conflict.note.content, "其他设备的新内容");
  assert.ok(!f.requests.some(r => r.query.startsWith("mutation")));
  f.service.dispose();
});

test("删除后页笔记会逐页核对；已被删除视为成功，不重发 mutation", async () => {
  const f = fixture(); f.rows(Array.from({ length: 21 }, (_, i) => rawNote({ id: `note${i}` })));
  await f.open(); const note = (await f.service.request("list", { ...params, offset: 20 })).rows[0];
  assert.equal((await f.service.request("delete", { ...params, noteId: note.id, baseVersion: note.version })).status, "deleted");
  const remaining = (await f.open()).rows[0]; f.rows([]);
  assert.equal((await f.service.request("delete", { ...params, noteId: remaining.id, baseVersion: remaining.version })).status, "deleted");
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  f.service.dispose();
});

test("删除响应丢失不会自动重试，持久保护阻止继续写同篇笔记", async () => {
  const fs = require("node:fs/promises"), path = require("node:path");
  const dir = await fs.mkdtemp(path.join(require("node:os").tmpdir(), "gode-note-delete-"));
  const journalPath = path.join(dir, "note-writes.json");
  const f = fixture({ journalPath }), note = (await f.open()).rows[0];
  const args = { ...params, noteId: note.id, baseVersion: note.version };
  f.respond(body => { if (body.query.startsWith("mutation")) throw new Error("response lost"); });
  await assert.rejects(f.service.request("delete", args), error => error.code === "TOOL_OUTCOME_UNKNOWN");
  await assert.rejects(f.service.request("delete", args), /结果未确认/);
  await assert.rejects(f.service.request("save", { ...args, content: "不要覆盖" }), /结果未确认/);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  f.service.dispose();
  const g = fixture({ journalPath }); await g.open();
  await assert.rejects(g.service.request("delete", args), /结果未确认/);
  await g.service.request("acknowledge", args); g.rows([]);
  assert.equal((await g.service.request("delete", args)).status, "deleted");
  assert.ok(!g.requests.some(r => r.query.startsWith("mutation")));
  g.service.dispose();
});

test("缺少 CSRF 不发送删除；删除在途时拒绝第二个写请求", async () => {
  const f = fixture(), note = (await f.open()).rows[0];
  const args = { ...params, noteId: note.id, baseVersion: note.version };
  f.csrf(""); await assert.rejects(f.service.request("delete", args), /登录验证/);
  assert.ok(!f.requests.some(r => r.query.startsWith("mutation")));
  f.csrf("csrf");
  let release, started; const ready = new Promise(resolve => { started = resolve; });
  f.respond(body => body.query.startsWith("mutation") ? new Promise(resolve => { release = resolve; started(); }) : undefined);
  const deleting = f.service.request("delete", args); await ready;
  await assert.rejects(f.service.request("save", { ...params, content: "并发保存" }), /正在保存或删除/);
  release(Response.json({ data: { noteDeleteUserNote: { ok: true } } }));
  assert.equal((await deleting).status, "deleted");
  f.service.dispose();
});
test("拒绝未登录、跨账号、非法参数和没有读取过的笔记更新", async () => {
  const f = fixture();
  for (const change of [{ accountSlug: "bob" }, { problemSlug: "../bad" }, { offset: -1 }, { offset: .1 }])
    await assert.rejects(f.service.request("list", { ...params, ...change }));
  assert.equal(f.requests.length, 0);
  await assert.rejects(f.service.request("save", { ...params, content: "修改", noteId: "bm90ZTox", baseVersion: "a".repeat(64) }), /先读取/);
  f.owner(null); await assert.rejects(f.open(), /先登录/); f.service.dispose();
});
test("创建和修改发送固定 mutation、Markdown 原文及 CSRF", async () => {
  const f = fixture(), page = await f.open();
  const content = "## 解题\n\n```java\nreturn 1;\n```";
  const created = await f.service.request("save", { ...params, content });
  assert.equal(created.status, "saved"); assert.equal(created.note.content, content);
  assert.match(f.requests.at(-1).query, /noteCreateCommonNote/);
  assert.equal(f.requests.at(-1).variables.targetId, "1001");
  assert.equal(f.requests.at(-1).options.headers["x-csrftoken"], "private-csrf");
  const updated = await f.service.request("save", { ...params, content: "更新", noteId: page.rows[0].id, baseVersion: page.rows[0].version });
  assert.equal(updated.status, "saved"); assert.match(f.requests.at(-1).query, /noteUpdateUserNote/);
  assert.deepEqual(f.requests.at(-1).variables, { noteId: page.rows[0].id, content: "更新", summary: "更新" });
  f.service.dispose();
});

test("力扣规范化换行后保存成功，使用返回正文和实际版本，不重复写入", async () => {
  const f = fixture(), content = "## 思路\r\n\r\n    code\r\n";
  const canonical = "## 思路\n\n    code\n\n";
  f.respond(body => body.query.startsWith("mutation") ? Response.json({ data: {
    noteCreateCommonNote: { ok: true, note: rawNote({ id: "normalized", content: canonical }) },
  } }) : undefined);
  const result = await f.service.request("save", { ...params, content });
  assert.equal(result.status, "saved"); assert.equal(result.note.content, canonical);
  f.rows([rawNote({ id: "normalized", content: canonical })]);
  assert.equal((await f.service.request("save", { ...params, content })).recovered, true);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  f.service.dispose();
});

test("保存和回执恢复接受当前题目链接前缀，返回云端原文且不重复写入", async () => {
  for (const updating of [false, true]) {
    const f = fixture(), original = (await f.open()).rows[0];
    const content = "11111\r\n    code\r\n", canonical = "[1. 两数之和](/problems/two-sum/) 11111\n    code\n";
    const id = updating ? original.id : "prefixed";
    const args = { ...params, content, ...(updating ? { noteId: id, baseVersion: original.version } : {}) };
    f.respond(body => body.query.startsWith("mutation") ? Response.json({ data: {
      [updating ? "noteUpdateUserNote" : "noteCreateCommonNote"]: { ok: true, note: rawNote({ id, content: canonical }) },
    } }) : undefined);
    const saved = await f.service.request("save", args);
    assert.equal(saved.status, "saved"); assert.equal(saved.note.content, canonical);
    f.rows([rawNote({ id, content: canonical })]);
    assert.equal((await f.service.request("save", args)).recovered, true);
    assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
    f.service.dispose();
  }
});

test("旧的未知保存可只读核对带题目链接的正文，不再次保存", async () => {
  const f = fixture(), content = "11111", canonical = "[1. 两数之和](/problems/two-sum/) 11111";
  f.respond(body => { if (body.query.startsWith("mutation")) throw new Error("response lost"); });
  await assert.rejects(f.service.request("save", { ...params, content }), e => e.code === "TOOL_OUTCOME_UNKNOWN");
  f.rows([rawNote({ id: "persisted", content: canonical })]);
  const recovered = await f.service.request("reconcile", { ...params, content });
  assert.equal(recovered.status, "saved"); assert.equal(recovered.note.content, canonical);
  assert.deepEqual((await f.open()).uncertainWrites, []);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  f.service.dispose();
});

test("题目链接不能掩盖正文变化、错误题目或多个前缀", async () => {
  const prefix = "[1. 两数之和](/problems/two-sum/) ", content = "abc\n    code";
  for (const actual of [
    "[36. 有效的数独](/problems/valid-sudoku/) " + content,
    prefix + "abc\ncode", prefix + "abc", prefix + prefix + content,
    prefix + " " + content, prefix + "<p>" + content + "</p>",
  ]) {
    const f = fixture();
    f.respond(body => body.query.startsWith("mutation") ? Response.json({ data: {
      noteCreateCommonNote: { ok: true, note: rawNote({ content: actual }) },
    } }) : undefined);
    f.rows([rawNote({ content: actual })]);
    await assert.rejects(f.service.request("save", { ...params, content }), e => e.code === "TOOL_OUTCOME_UNKNOWN");
    assert.equal((await f.service.request("reconcile", { ...params, content })).status, "unresolved");
    assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
    f.service.dispose();
  }
});

test("保存回传滞后时只读核对该笔记，核对成功后返回实际云端正文", async () => {
  const f = fixture(), content = "已经保存的新正文";
  f.respond(body => {
    if (!body.query.startsWith("mutation")) return;
    f.rows([rawNote({ id: "created", content })]);
    return Response.json({ data: { noteCreateCommonNote: { ok: true, note: rawNote({ id: "created", content: "旧的回传" }) } } });
  });
  const result = await f.service.request("save", { ...params, content });
  assert.equal(result.note.content, content);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  assert.ok(f.requests.at(-1).query.includes("workbenchNotes("));
  assert.deepEqual((await f.open()).uncertainWrites, []);
  f.service.dispose();
});

test("已保存但响应丢失：重启后刷新核对唯一正文，解除未知状态，不创建第二篇", async () => {
  const fs = require("node:fs/promises"), path = require("node:path");
  const dir = await fs.mkdtemp(path.join(require("node:os").tmpdir(), "gode-note-reconcile-"));
  const journalPath = path.join(dir, "journal.json"), content = "用户的笔记\r\n    保留缩进\r\n";
  const f = fixture({ journalPath });
  f.respond(body => { if (body.query.startsWith("mutation")) throw new Error("response lost"); });
  await assert.rejects(f.service.request("save", { ...params, content }), e => e.code === "TOOL_OUTCOME_UNKNOWN");
  f.service.dispose();
  const g = fixture({ journalPath }); g.rows([rawNote({ id: "persisted", content: "用户的笔记\n    保留缩进\n" })]);
  assert.deepEqual((await g.open()).uncertainWrites, ["new"]);
  const recovered = await g.service.request("reconcile", { ...params, content });
  assert.equal(recovered.status, "saved"); assert.equal(recovered.note.id, "persisted");
  assert.equal(recovered.recovered, true);
  assert.deepEqual((await g.open()).uncertainWrites, []);
  assert.equal(g.requests.filter(r => r.query.startsWith("mutation")).length, 0);
  assert.equal((await g.service.request("save", { ...params, content })).recovered, true);
  assert.equal(g.requests.filter(r => r.query.startsWith("mutation")).length, 0);
  g.service.dispose();
});

test("正文被截断、缩进被改、同名同内容多篇或草稿变更，不猜测保存成功", async () => {
  for (const rows of [
    [rawNote({ content: "abc" })],
    [rawNote({ content: "abc\ncode" })],
    [rawNote({ id: "a", content: "abc\n    code" }), rawNote({ id: "b", content: "abc\n    code" })],
  ]) {
    const f = fixture(), content = "abc\n    code";
    f.respond(body => { if (body.query.startsWith("mutation")) throw new Error("response lost"); });
    await assert.rejects(f.service.request("save", { ...params, content }));
    f.rows(rows);
    assert.equal((await f.service.request("reconcile", { ...params, content })).status, "unresolved");
    assert.equal((await f.service.request("reconcile", { ...params, content: "其他草稿" })).status, "unresolved");
    assert.ok((await f.open()).uncertainWrites.includes("new"));
    assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
    f.service.dispose();
  }
});

test("更新结果未知后按原版本核对，保留跨设备变化保护且不再次发送保存", async () => {
  const f = fixture(), note = (await f.open()).rows[0], content = "更新后的笔记";
  f.respond(body => { if (body.query.startsWith("mutation")) throw new Error("response lost"); });
  const args = { ...params, noteId: note.id, baseVersion: note.version, content };
  await assert.rejects(f.service.request("save", args));
  f.rows([rawNote({ content: "其他设备的内容" })]);
  assert.equal((await f.service.request("reconcile", args)).status, "unresolved");
  f.rows([rawNote({ content, updatedAt: "2026-11-11T00:00:00Z" })]);
  const recovered = await f.service.request("reconcile", args);
  assert.equal(recovered.status, "saved"); assert.notEqual(recovered.note.version, note.version);
  assert.deepEqual((await f.open()).uncertainWrites, []);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  f.service.dispose();
});
test("检测其他设备修改时返回冲突，不发送写入请求", async () => {
  const f = fixture(), page = await f.open(); f.rows([rawNote({ content: "其他设备的新内容" })]);
  const result = await f.service.request("save", { ...params, content: "本地草稿", noteId: page.rows[0].id, baseVersion: page.rows[0].version });
  assert.equal(result.status, "conflict"); assert.equal(result.note.content, "其他设备的新内容");
  assert.ok(!f.requests.some(r => r.query.startsWith("mutation"))); f.service.dispose();
});
test("同题多页笔记完整读取，更新前可查到后页笔记", async () => {
  const f = fixture(); f.rows(Array.from({ length: 21 }, (_, i) => rawNote({ id: `note${i}` })));
  const first = await f.open(); assert.equal(first.hasMore, true); assert.equal(first.nextOffset, 20);
  const next = await f.service.request("list", { ...params, offset: first.nextOffset });
  assert.equal(next.rows.length, 1); assert.equal(next.hasMore, false);
  const note = next.rows[0];
  const result = await f.service.request("save", { ...params, noteId: note.id, baseVersion: note.version, content: "后页修改" });
  assert.equal(result.status, "saved"); assert.equal(result.note.id, "note20"); f.service.dispose();
});
test("合并同页读取、阻止同时保存；清理账户后丢弃迟到结果", async () => {
  const f = fixture(); const [a, b] = await Promise.all([f.open(), f.open()]); assert.deepEqual(a, b); assert.equal(f.requests.length, 2);
  let release, started; const ready = new Promise(resolve => { started = resolve; });
  f.respond(body => body.query.startsWith("mutation") ? new Promise(resolve => { release = resolve; started(); }) : undefined);
  const saving = f.service.request("save", { ...params, content: "新建" }); await ready;
  assert.equal(f.service.isActive(), true);
  await assert.rejects(f.service.request("save", { ...params, content: "新建" }), /正在保存/);
  const request = f.requests.at(-1); f.owner({ slug: "bob", generation: 2 }); f.service.clear();
  assert.equal(request.options.signal.aborted, true);
  release(Response.json({ data: { noteCreateCommonNote: { ok: true, note: rawNote() } } }));
  await assert.rejects(saving, /账号已变化/); f.service.dispose();
});
test("服务端拒绝、限流与不确定保存不自动重试", async () => {
  for (const status of [403, 429]) {
    const f = fixture(); await f.open();
    f.respond(() => new Response("denied", { status }));
    await assert.rejects(f.service.request("save", { ...params, content: "内容" }), /保存结果未确认/);
    assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
    if (status === 429) { const count = f.requests.length; await assert.rejects(f.open(), /过于频繁/); assert.equal(count, f.requests.length); }
    f.service.dispose();
  }
  const f = fixture(); await f.open(); f.respond(body => body.query.startsWith("mutation")
    ? Response.json({ data: { noteCreateCommonNote: { ok: false, note: null } } }) : undefined);
  await assert.rejects(f.service.request("save", { ...params, content: "内容" }), /尚未确认/);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1); f.service.dispose();
});
test("缺少 CSRF、删除的笔记、错题笔记格式不会触发写入", async () => {
  const f = fixture(), page = await f.open(); f.csrf("");
  await assert.rejects(f.service.request("save", { ...params, content: "内容" }), /登录验证信息不完整/);
  f.csrf("csrf"); f.rows([]);
  await assert.rejects(f.service.request("save", { ...params, content: "内容", noteId: page.rows[0].id, baseVersion: page.rows[0].version }), /已删除/);
  f.rows([rawNote({ targetId: "wrong" })]); await assert.rejects(f.open(), /格式异常/);
  assert.ok(!f.requests.some(r => r.query.startsWith("mutation"))); f.service.dispose();
});

test("保存响应丢失后阻止重复创建，重启仍保留保护；只有人工核对才能解除", async () => {
  const fs = require("node:fs/promises"), path = require("node:path");
  const dir = await fs.mkdtemp(path.join(require("node:os").tmpdir(), "gode-note-journal-"));
  const journalPath = path.join(dir, "note-writes.json");
  const f = fixture({ journalPath }); await f.open();
  f.respond(body => { if (body.query.startsWith("mutation")) throw new Error("response lost"); });
  await assert.rejects(f.service.request("save", { ...params, content: "私有原文" }), error => error.code === "TOOL_OUTCOME_UNKNOWN");
  await assert.rejects(f.service.request("save", { ...params, content: "换一个内容也不能绕过" }), /上次保存结果未确认/);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 1);
  const disk = await fs.readFile(journalPath, "utf8");
  assert.ok(!disk.includes("私有原文") && !disk.includes("private-csrf") && !disk.includes("alice"));
  f.service.dispose();
  const g = fixture({ journalPath });
  assert.deepEqual((await g.open()).uncertainWrites, ["new"]);
  await assert.rejects(g.service.request("save", { ...params, content: "私有原文" }), /上次保存结果未确认/);
  await g.service.request("acknowledge", params);
  assert.equal((await g.service.request("save", { ...params, content: "已核对后新建" })).status, "saved");
  g.service.dispose();
});

test("已确认保存的同内容重试重新读取回执，重启后不再次 mutation", async () => {
  const fs = require("node:fs/promises"), path = require("node:path");
  const dir = await fs.mkdtemp(path.join(require("node:os").tmpdir(), "gode-note-receipt-"));
  const journalPath = path.join(dir, "note-writes.json");
  const f = fixture({ journalPath }); const saved = await f.service.request("save", { ...params, content: "可靠写入" }); f.service.dispose();
  const g = fixture({ journalPath }); g.rows([rawNote({ id: saved.note.id, content: "可靠写入" })]);
  const recovered = await g.service.request("save", { ...params, content: "可靠写入" });
  assert.equal(recovered.recovered, true); assert.equal(recovered.note.id, saved.note.id);
  assert.equal(g.requests.filter(r => r.query.startsWith("mutation")).length, 0);
  g.rows([rawNote({ id: saved.note.id, content: "另一设备的新版本" })]);
  assert.equal((await g.service.request("save", { ...params, content: "可靠写入" })).status, "conflict");
  g.service.dispose();
});

test("更新回执匹配原版本，取得新版本后可以主动恢复旧正文", async () => {
  const f = fixture(), original = (await f.open()).rows[0];
  const args = { ...params, noteId: original.id, baseVersion: original.version, content: "新内容" };
  const updated = (await f.service.request("save", args)).note;
  f.rows([rawNote({ content: updated.content, updatedAt: updated.updatedAt })]);
  assert.equal((await f.service.request("save", args)).recovered, true);
  const restored = (await f.service.request("save", { ...args, content: original.content, baseVersion: updated.version })).note;
  f.rows([rawNote({ content: restored.content, updatedAt: restored.updatedAt })]);
  const again = await f.service.request("save", { ...args, baseVersion: restored.version });
  assert.equal(again.status, "saved"); assert.equal(again.recovered, undefined);
  assert.equal(f.requests.filter(r => r.query.startsWith("mutation")).length, 3); f.service.dispose();
});

test("取消实际网络请求：已发出的保存保持未知，派发前取消不产生 mutation", async () => {
  const f = fixture(); await f.open(); const controller = new AbortController();
  let started; const ready = new Promise(resolve => { started = resolve; });
  f.respond((body, options) => {
    if (!body.query.startsWith("mutation")) return;
    return new Promise((resolve, reject) => {
      options.signal.addEventListener("abort", () => reject(options.signal.reason), { once: true }); started();
    });
  });
  const saving = f.service.request("save", { ...params, content: "等待取消" }, controller.signal);
  await ready; controller.abort();
  await assert.rejects(saving, error => error.code === "TOOL_OUTCOME_UNKNOWN");
  await assert.rejects(f.service.request("save", { ...params, content: "等待取消" }), /保存结果未确认/);
  const before = f.requests.length;
  await assert.rejects(f.service.request("save", { ...params, content: "另一次" }, AbortSignal.abort()));
  assert.equal(f.requests.length, before); f.service.dispose();
});

test("整体请求预算到期后取消在途读取并分类超时", async () => {
  const f = fixture({ requestTimeoutMs: 30 });
  f.respond((body, options) => new Promise((resolve, reject) => {
    options.signal.addEventListener("abort", () => reject(options.signal.reason), { once: true });
  }));
  const keepAlive = setTimeout(() => {}, 500);
  try { await assert.rejects(f.open(), error => error.code === "TOOL_TIMEOUT"); }
  finally { clearTimeout(keepAlive); f.service.dispose(); }
});

test("单次 HTTP 先于整体预算超时仍保留超时分类", async () => {
  const f = fixture({ requestTimeoutMs: 2000, httpTimeoutMs: 20 });
  f.respond((body, options) => new Promise((resolve, reject) => {
    options.signal.addEventListener("abort", () => reject(options.signal.reason), { once: true });
  }));
  const keepAlive = setTimeout(() => {}, 500);
  try { await assert.rejects(f.open(), error => error.code === "TOOL_TIMEOUT"); }
  finally { clearTimeout(keepAlive); f.service.dispose(); }
});

test("确认记录不可写时不派发 mutation", async () => {
  const fs = require("node:fs/promises"), path = require("node:path");
  const dir = await fs.mkdtemp(path.join(require("node:os").tmpdir(), "gode-note-unwritable-"));
  const file = path.join(dir, "not-a-directory"); await fs.writeFile(file, "block");
  const f = fixture({ journalPath: path.join(file, "journal.json") });
  await assert.rejects(f.service.request("save", { ...params, content: "禁止丢失保护" }), /确认记录无法/);
  assert.ok(!f.requests.some(r => r.query.startsWith("mutation"))); f.service.dispose();
});
