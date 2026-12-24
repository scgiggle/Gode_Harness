const { createHash, randomUUID } = require("node:crypto");
const { createNoteWriteJournal } = require("./learning/note-write-journal.cjs");
const FIELDS = "id content summary noteType targetId updatedAt";
const QUESTION = `query workbenchNoteQuestion($slug:String!){question(titleSlug:$slug){questionId titleSlug}}`;
const LIST = `query workbenchNotes($targetId:String!,$skip:Int!){
  noteOneTargetCommonNote(noteType:COMMON_QUESTION,targetId:$targetId,limit:20,skip:$skip){count userNotes{${FIELDS}}}
}`;
const CREATE = `mutation workbenchNoteCreate($content:String!,$targetId:String!,$summary:String!){
  noteCreateCommonNote(content:$content,noteType:COMMON_QUESTION,targetId:$targetId,summary:$summary){ok note{${FIELDS}}}
}`;
const UPDATE = `mutation workbenchNoteUpdate($content:String!,$noteId:ID!,$summary:String!){
  noteUpdateUserNote(content:$content,noteId:$noteId,summary:$summary){ok note{${FIELDS}}}
}`;
const DELETE = `mutation workbenchNoteDelete($noteId:ID!){noteDeleteUserNote(noteId:$noteId){ok}}`;
const slugOk = value => typeof value === "string" && /^[a-zA-Z0-9_-]{1,240}$/.test(value);
const idOk = value => typeof value === "string" && /^[A-Za-z0-9_+/=-]{1,160}$/.test(value);
const hash = value => createHash("sha256").update(value).digest("hex");
// 仅兼容换行表示和文末换行，不忽略正文空格、代码缩进、HTML 或内容截断。
const sameContent = (left, right) => left.replace(/\r\n?/g, "\n").replace(/\n+$/, "") === right.replace(/\r\n?/g, "\n").replace(/\n+$/, "");
// 力扣会在正文前添加关联题目链接；仅接受当前题目的一个前缀，正文仍严格核对。
function matchesSavedContent(actual, expected, problemSlug) {
  if (sameContent(actual, expected)) return true;
  const prefix = /^\[\d+\. [^\]\r\n]+\]\(\/problems\/([a-zA-Z0-9_-]+)\/\) /.exec(actual);
  return !!prefix && prefix[1] === problemSlug && sameContent(actual.slice(prefix[0].length), expected);
}
function noteOf(raw, targetId) {
  if (!raw || !idOk(raw.id) || raw.targetId !== targetId || raw.noteType !== "COMMON_QUESTION" ||
      typeof raw.content !== "string" || typeof raw.updatedAt !== "string") throw new Error("力扣笔记格式异常，请刷新后重试");
  return { id: raw.id, content: raw.content, summary: typeof raw.summary === "string" ? raw.summary.slice(0, 300) : "",
    updatedAt: raw.updatedAt, version: hash(JSON.stringify([raw.id, targetId, raw.content, raw.updatedAt])) };
}

function createLeetcodeNotes({ accountSession, currentAccount, verifyAccount, confirmAccount, journalPath, requestTimeoutMs = 60000, httpTimeoutMs = 20000 }) {
  const controllers = new Set(), questions = new Map(), known = new Map(), pending = new Map(), writes = new Set();
  const journal = createNoteWriteJournal(journalPath);
  const writeKey = (owner, slug, noteId) => hash(JSON.stringify([owner.slug, slug, noteId || "new"]));
  let disposed = false, cooldownUntil = 0;
  function clear() { for (const c of controllers) c.abort(); controllers.clear(); questions.clear(); known.clear(); pending.clear(); }
  function same(owner) {
    const now = currentAccount();
    if (disposed || !now || now.slug !== owner.slug || now.generation !== owner.generation)
      throw new Error("力扣账号已变化，请重新打开笔记");
  }
  const scope = owner => `${owner.generation}:${owner.slug}`;
  async function graphql(query, variables, slug, owner, mutation = false, signal, onSent = () => {}) {
    same(owner);
    signal?.throwIfAborted();
    if (Date.now() < cooldownUntil) throw new Error("力扣请求过于频繁，请稍后重试");
    const abort = new AbortController(); controllers.add(abort); let sent = false, requestSignal;
    try {
      const csrf = (await accountSession.cookies.get({ url: "https://leetcode.cn/", name: "csrftoken" }))[0]?.value;
      same(owner);
      signal?.throwIfAborted();
      if (mutation && !csrf) throw new Error("力扣登录验证信息不完整，请重新登录后保存");
      requestSignal = AbortSignal.any([abort.signal, AbortSignal.timeout(httpTimeoutMs), ...(signal ? [signal] : [])]);
      sent = true; onSent();
      const r = await accountSession.fetch("https://leetcode.cn/graphql/", {
        method: "POST", credentials: "include", redirect: "error",
        headers: { "Content-Type": "application/json", Accept: "application/json", Origin: "https://leetcode.cn",
          Referer: `https://leetcode.cn/problems/${slug}/description/`, ...(csrf ? { "x-csrftoken": csrf } : {}) },
        body: JSON.stringify({ query, variables }), signal: requestSignal,
      });
      console.info(`[leetcode-notes] ${mutation ? "write" : "read"} HTTP=${r.status}`);
      same(owner);
      if (r.status === 429) { cooldownUntil = Date.now() + 60000; throw new Error("力扣请求过于频繁，请稍后重试"); }
      if (r.status === 401 || r.status === 403) throw new Error("力扣要求登录或安全验证，请在账号窗口完成后重试");
      if (!r.ok) throw new Error(`力扣笔记请求失败（HTTP ${r.status}）`);
      const raw = await r.text(); same(owner);
      if (raw.length > 5_000_000) throw new Error("力扣笔记内容过大，请在力扣页面查看");
      let body; try { body = JSON.parse(raw); } catch { throw new Error("力扣返回了验证页面，请在账号窗口完成验证后重试"); }
      if (body.errors?.length || !body.data) throw new Error("力扣未能完成笔记请求，请确认登录状态后重试");
      await confirmAccount(owner); same(owner);
      return body.data;
    } catch (cause) {
      const message = /力扣|账号/.test(cause?.message || "") ? cause.message : "连接力扣笔记失败或超时";
      const error = new Error(message + (mutation && sent ? "；写入结果未确认，请刷新笔记并核对力扣原文" : ""));
      const cancelled = requestSignal?.aborted || signal?.aborted;
      const reason = requestSignal?.reason ?? signal?.reason;
      error.code = mutation && sent ? "TOOL_OUTCOME_UNKNOWN" : cancelled
        ? (reason?.name === "TimeoutError" ? "TOOL_TIMEOUT" : "TOOL_ABORTED") : "NOTES_OPERATION_FAILED";
      throw error;
    } finally { controllers.delete(abort); }
  }
  async function target(slug, owner, signal) {
    signal?.throwIfAborted();
    const key = `${scope(owner)}:${slug}`;
    if (questions.has(key)) return questions.get(key);
    const data = (await graphql(QUESTION, { slug }, slug, owner, false, signal)).question;
    if (!data || data.titleSlug !== slug || typeof data.questionId !== "string" || !/^[1-9]\d{0,15}$/.test(data.questionId))
      throw new Error("力扣未返回当前题目的笔记标识，请重新打开题目");
    questions.set(key, data.questionId);
    if (questions.size > 500) questions.delete(questions.keys().next().value);
    return data.questionId;
  }
  async function readPage(slug, targetId, offset, owner, signal) {
    const data = (await graphql(LIST, { targetId, skip: offset }, slug, owner, false, signal)).noteOneTargetCommonNote;
    if (!data || !Number.isSafeInteger(data.count) || data.count < 0 || !Array.isArray(data.userNotes) || data.userNotes.length > 20 ||
      (!data.userNotes.length && offset < data.count)) throw new Error("力扣笔记列表格式异常，请刷新后重试");
    return { rows: data.userNotes.map(raw => noteOf(raw, targetId)), total: data.count,
      nextOffset: offset + data.userNotes.length, hasMore: offset + data.userNotes.length < data.count };
  }
  function remember(owner, slug, rows) {
    for (const note of rows) known.set(`${scope(owner)}:${slug}:${note.id}`, note);
    while (known.size > 1000) known.delete(known.keys().next().value);
  }
  async function findNote(slug, targetId, noteId, owner, signal) {
    for (let skip = 0; skip <= 2000;) {
      const page = await readPage(slug, targetId, skip, owner, signal);
      const note = page.rows.find(row => row.id === noteId);
      if (note || !page.hasMore) return note;
      skip = page.nextOffset;
    }
    throw new Error("笔记过多，无法完整核对，请到力扣页面查看");
  }
  async function reconcileSave(params, owner, signal) {
    const { problemSlug, accountSlug, noteId, content, baseVersion } = params;
    const operationKey = writeKey(owner, problemSlug, noteId);
    const fingerprint = hash(JSON.stringify([content, noteId ? baseVersion : null]));
    const pendingWrite = journal.pending(operationKey);
    const receipt = journal.receipt(operationKey, fingerprint);
    const unresolved = { accountSlug, problemSlug, status: "unresolved" };
    if (pendingWrite && pendingWrite.fingerprint !== fingerprint) return unresolved;
    if (!pendingWrite && !receipt) return unresolved;
    const targetId = await target(problemSlug, owner, signal);
    let matches = [];
    const expectedId = receipt?.noteId || noteId;
    if (expectedId) {
      const note = await findNote(problemSlug, targetId, expectedId, owner, signal);
      if (note && matchesSavedContent(note.content, content, problemSlug)) matches = [note];
    } else {
      // 新建响应丢失时，只在完整列表中有唯一正文匹配时恢复，不猜测、不再次写入。
      for (let skip = 0; skip <= 2000;) {
        const page = await readPage(problemSlug, targetId, skip, owner, signal);
        matches.push(...page.rows.filter(note => matchesSavedContent(note.content, content, problemSlug)));
        if (matches.length > 1) return unresolved;
        if (!page.hasMore) break;
        if (page.nextOffset > 2000) return unresolved;
        skip = page.nextOffset;
      }
    }
    if (matches.length !== 1) return unresolved;
    same(owner);
    const note = matches[0];
    journal.confirm(operationKey, fingerprint, note.id);
    remember(owner, problemSlug, [note]);
    return { accountSlug, problemSlug, status: "saved", recovered: true, note };
  }
  async function perform(action, params, signal, independent) {
    if (disposed) throw new Error("力扣笔记服务已关闭");
    const { accountSlug, problemSlug, offset = 0, noteId, content, baseVersion } = params;
    if (!slugOk(accountSlug) || !slugOk(problemSlug) || !["list", "save", "delete", "acknowledge", "reconcile"].includes(action) ||
      (noteId !== undefined && !idOk(noteId)) ||
      !Number.isSafeInteger(offset) || offset < 0 || offset > 1000000 ||
      (action === "delete" && (!idOk(noteId) || typeof baseVersion !== "string" || !/^[a-f0-9]{64}$/.test(baseVersion))) ||
      (["save", "reconcile"].includes(action) && (typeof content !== "string" || content.length > 200000 ||
        (noteId !== undefined && (!idOk(noteId) || typeof baseVersion !== "string" || !/^[a-f0-9]{64}$/.test(baseVersion))))))
      throw new Error("力扣笔记参数错误");
    const owner = action !== "list" ? await verifyAccount() : currentAccount() || await verifyAccount();
    if (owner.slug !== accountSlug) throw new Error("力扣账号已变化，请重新打开笔记");
    same(owner);
    signal.throwIfAborted();
    const key = `${scope(owner)}:${problemSlug}`;
    if (action === "reconcile") {
      if (writes.has(key)) throw new Error("笔记仍在保存，请稍后核对");
      writes.add(key);
      try { return await reconcileSave(params, owner, signal); }
      finally { writes.delete(key); }
    }
    if (action === "acknowledge") {
      if (writes.has(key)) throw new Error("笔记仍在保存，请等待本次操作结算后再核对");
      journal.acknowledge(writeKey(owner, problemSlug, noteId));
      return { accountSlug, problemSlug, status: "acknowledged" };
    }
    if (action === "list") {
      const readKey = `${key}:${offset}${independent ? ":" + randomUUID() : ""}`;
      if (pending.has(readKey)) return pending.get(readKey);
      const task = (async () => {
        const targetId = await target(problemSlug, owner, signal), page = await readPage(problemSlug, targetId, offset, owner, signal);
        same(owner); remember(owner, problemSlug, page.rows);
        const candidates = ["new", ...page.rows.map(row => row.id)];
        return { accountSlug, problemSlug, ...page, uncertainWrites: candidates.filter(id => journal.has(writeKey(owner, problemSlug, id === "new" ? undefined : id))) };
      })();
      pending.set(readKey, task);
      try { return await task; } finally { if (pending.get(readKey) === task) pending.delete(readKey); }
    }
    if (writes.has(key)) throw new Error("当前题目的笔记正在保存或删除，请勿重复操作");
    const operationKey = writeKey(owner, problemSlug, noteId);
    if (action === "delete") {
      if (journal.has(operationKey)) throw new Error("上次写入结果未确认，请刷新笔记核对原文，并在笔记页面确认后再操作");
      const fingerprint = hash(JSON.stringify(["delete", noteId, baseVersion]));
      if (!known.has(`${key}:${noteId}`) && !journal.receipt(operationKey, fingerprint))
        throw new Error("请先读取当前题目的云端笔记，再删除");
      writes.add(key);
      let marked = false, mutationSent = false;
      try {
        const targetId = await target(problemSlug, owner, signal);
        let latest;
        for (let skip = 0;;) {
          const page = await readPage(problemSlug, targetId, skip, owner, signal);
          latest = page.rows.find(row => row.id === noteId);
          if (latest || !page.hasMore) break;
          if (page.nextOffset > 2000) throw new Error("笔记过多，无法完整核对，请到力扣页面删除");
          skip = page.nextOffset;
        }
        if (latest && latest.version !== baseVersion) {
          remember(owner, problemSlug, [latest]);
          return { accountSlug, problemSlug, status: "conflict", note: latest };
        }
        if (latest) {
          signal.throwIfAborted();
          journal.begin(operationKey, fingerprint); marked = true;
          const result = await graphql(DELETE, { noteId }, problemSlug, owner, true, signal, () => { mutationSent = true; });
          if (result.noteDeleteUserNote?.ok !== true) throw new Error("力扣尚未确认笔记删除成功");
          same(owner);
          journal.confirm(operationKey, fingerprint, noteId); marked = false;
        }
        known.delete(`${key}:${noteId}`);
        return { accountSlug, problemSlug, status: "deleted", noteId };
      } catch (cause) {
        if (mutationSent) {
          const error = new Error(cause.message + "；删除结果未确认，请刷新列表并到力扣核对，勿重复操作");
          error.code = "TOOL_OUTCOME_UNKNOWN"; throw error;
        }
        throw cause;
      } finally {
        writes.delete(key);
        if (marked && !mutationSent) journal.acknowledge(operationKey);
      }
    }
    // 更新重试须同时匹配原版本；拿到新版本后可以主动改回以前的内容。
    const operationFingerprint = hash(JSON.stringify([content, noteId ? baseVersion : null]));
    if (journal.has(operationKey)) {
      const error = new Error("上次保存结果未确认，请刷新笔记核对原文，并在笔记页面确认后再保存，勿重复创建");
      error.code = "TOOL_OUTCOME_UNKNOWN"; throw error;
    }
    writes.add(key);
    let marked = false, mutationSent = false;
    try {
      const targetId = await target(problemSlug, owner, signal);
      const receipt = journal.receipt(operationKey, operationFingerprint);
      if (receipt) {
        // 桌面已确认保存，但 Java/页面可能丢失响应；重新读取核对，不重复 mutation。
        for (let skip = 0; skip <= 2000;) {
          const page = await readPage(problemSlug, targetId, skip, owner, signal);
          const note = page.rows.find(row => row.id === receipt.noteId);
          if (note) {
            remember(owner, problemSlug, [note]);
            if (!matchesSavedContent(note.content, content, problemSlug)) return { accountSlug, problemSlug, status: "conflict", note };
            return { accountSlug, problemSlug, status: "saved", recovered: true, note };
          }
          if (!page.hasMore) break;
          skip = page.nextOffset;
        }
        throw new Error("上次保存的笔记当前无法核对，请在力扣检查；保存结果未确认，勿重复创建");
      }
      if (noteId) {
        const previous = known.get(`${key}:${noteId}`);
        if (!previous) throw new Error("请先读取当前题目的云端笔记，再保存修改");
        // 力扣没有版本条件更新接口；保存前重新读取，检测其他设备的修改。
        let latest;
        for (let skip = 0; skip <= 2000;) {
          const page = await readPage(problemSlug, targetId, skip, owner, signal);
          latest = page.rows.find(row => row.id === noteId);
          if (latest || !page.hasMore) break;
          skip = page.nextOffset;
        }
        if (!latest) throw new Error("这篇云端笔记已删除或不可用，请保留草稿并刷新列表");
        if (latest.version !== baseVersion) {
          remember(owner, problemSlug, [latest]);
          return { accountSlug, problemSlug, status: "conflict", note: latest };
        }
      } else if (!content.trim()) throw new Error("请先填写笔记内容");
      const summary = content.replace(/[`#*_>\[\]]/g, "").replace(/\s+/g, " ").trim().slice(0, 100) || "题目笔记";
      signal.throwIfAborted();
      journal.begin(operationKey, operationFingerprint); marked = true;
      const result = await graphql(noteId ? UPDATE : CREATE, noteId ? { content, noteId, summary } : { content, targetId, summary }, problemSlug, owner, true, signal, () => { mutationSent = true; });
      const saved = noteId ? result.noteUpdateUserNote : result.noteCreateCommonNote;
      if (saved?.ok !== true || !saved.note) throw new Error("力扣尚未确认笔记保存成功，请刷新后核对，勿重复创建");
      let note = noteOf(saved.note, targetId);
      if (noteId && note.id !== noteId) throw new Error("力扣返回的笔记标识与本次保存不一致，请刷新后核对");
      if (!matchesSavedContent(note.content, content, problemSlug)) {
        // mutation 回传可能滞后；只回查该笔记，不重新提交，也不接受正文被截断。
        const persisted = await findNote(problemSlug, targetId, note.id, owner, signal);
        if (!persisted || !matchesSavedContent(persisted.content, content, problemSlug)) throw new Error("力扣返回的笔记与本次保存不一致，请刷新后核对");
        note = persisted;
      }
      same(owner); remember(owner, problemSlug, [note]);
      journal.confirm(operationKey, operationFingerprint, note.id); marked = false;
      return { accountSlug, problemSlug, status: "saved", note };
    } catch (cause) {
      if (mutationSent) {
        const error = new Error(cause.message + (/保存结果未确认/.test(cause.message) ? "" : "；保存结果未确认，请刷新核对原文，勿重复创建"));
        error.code = "TOOL_OUTCOME_UNKNOWN"; throw error;
      }
      throw cause;
    } finally {
      writes.delete(key);
      if (marked && !mutationSent) journal.acknowledge(operationKey);
    }
  }
  async function request(action, params = {}, externalSignal) {
    const controller = new AbortController(); controllers.add(controller);
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(requestTimeoutMs), ...(externalSignal ? [externalSignal] : [])]);
    try { return await perform(action, params, signal, !!externalSignal); }
    finally { controllers.delete(controller); }
  }
  return { request, clear, isActive: () => controllers.size > 0,
    dispose() { disposed = true; clear(); } };
}
module.exports = { createLeetcodeNotes };
