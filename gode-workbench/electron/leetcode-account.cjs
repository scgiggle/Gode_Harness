const {
  mkdir,
  readFile,
  rename,
  writeFile,
  unlink,
} = require("node:fs/promises");
const { createHash } = require("node:crypto");
const { setTimeout: delay } = require("node:timers/promises");
const path = require("node:path");
const { createLeetcodeSubmissions } = require("./leetcode-submissions.cjs");
const { createLeetcodeSolutions } = require("./leetcode-solutions.cjs");
const { createLeetcodeNotes } = require("./leetcode-notes.cjs");
const { createLeetcodeFavorites } = require("./leetcode-favorites.cjs");

const USER_QUERY = `query { userStatus { isSignedIn username userSlug avatar } }`;
const PROGRESS_QUERY = `query progress($skip:Int,$limit:Int) {
  problemsetQuestionList(categorySlug:"",skip:$skip,limit:$limit,filters:{}) {
    total questions { titleSlug status }
  }
}`;

function officialUrl(value) {
  try {
    const url = new URL(value);
    return (
      url.protocol === "https:" &&
      !url.username &&
      !url.password &&
      (url.hostname === "leetcode.cn" || url.hostname.endsWith(".leetcode.cn"))
    );
  } catch {
    return false;
  }
}

function abortedNavigation(cause) {
  return (
    cause?.code === "ERR_ABORTED" ||
    cause?.errno === -3 ||
    /\bERR_ABORTED\b/.test(String(cause?.message || ""))
  );
}

// Credentials stay in this Electron session. Only profile and progress cross IPC.
function createLeetcodeAccount({
  session,
  BrowserWindow,
  getParent,
  storageDir,
  onChange = () => {},
  resolveProblemTitles,
}) {
  const accountSession = session.fromPartition("persist:leetcode-account");
  accountSession.setPermissionRequestHandler(
    (_contents, _permission, callback) => callback(false),
  );
  accountSession.setPermissionCheckHandler(() => false);
  let loginWindow,
    user = null,
    verified = false,
    snapshot = null;
  let syncing = false,
    fetched = 0,
    total = 0,
    error = "",
    navigationError = "",
    connectionError = "";
  let resumeAvailable = false,
    syncMode = null,
    fullSyncRequired = false,
    cooldownUntil = 0,
    lastVerifiedAt = 0,
    lastProgressRequestAt = 0;
  let generation = 0,
    controller,
    verification,
    loginCheckNeeded = false,
    loginTimer,
    loginAttempts = 0,
    revision = 0,
    disposed = false,
    loggingOut = false;
  const sessionFingerprints = new Map();
  const judgedProgress = new Map();
  let snapshotWrites = Promise.resolve();
  let submissions, notes, favorites;
  const solutions = createLeetcodeSolutions({
    accountSession,
    scope: () => `${generation}:${verified && user ? user.slug : "anonymous"}`,
  });
  function cookieKey(cookie) {
    return `${String(cookie.domain || "leetcode.cn").replace(/^\./, "")}${cookie.path || "/"}`;
  }
  function cookieFingerprint(cookie) {
    return typeof cookie.value === "string"
      ? createHash("sha256").update(cookie.value).digest("hex")
      : undefined;
  }

  function state() {
    const progress = new Map((snapshot?.progress ?? []).map(p => [p.slug, p.status]));
    for (const [slug, status] of judgedProgress)
      if (progress.get(slug) !== "ac") progress.set(slug, status);
    return {
      user,
      revision,
      verified,
      syncing,
      syncMode,
      fullSyncRequired,
      fetched,
      total,
      resumeAvailable,
      cooldownUntil,
      error: connectionError || error || navigationError,
      loginOpen: Boolean(loginWindow && !loginWindow.isDestroyed()),
      updatedAt: snapshot?.updatedAt ?? null,
      fullUpdatedAt: snapshot?.fullUpdatedAt ?? snapshot?.updatedAt ?? null,
      progress: [...progress].map(([slug, status]) => ({ slug, status })),
    };
  }
  function publish() {
    revision++;
    try {
      onChange(state());
    } catch {
      /* A closing workbench must not interrupt the account operation. */
    }
  }
  function stopLoginCheck() {
    clearTimeout(loginTimer);
    loginTimer = undefined;
  }
  function invalidate() {
    generation++;
    submissions?.cancel();
    solutions.clear();
    notes?.clear();
    favorites?.clear();
    judgedProgress.clear();
    stopLoginCheck();
    loginCheckNeeded = false;
    controller?.abort();
    syncing = false;
    syncMode = null;
    fullSyncRequired = false;
    user = null;
    verified = false;
    snapshot = null;
    fetched = total = 0;
    resumeAvailable = false;
    lastVerifiedAt = 0;
    verification = undefined;
    publish();
  }
  async function hasLoginCookie() {
    const cookies = await accountSession.cookies.get({
      url: "https://leetcode.cn/",
      name: "LEETCODE_SESSION",
    });
    for (const cookie of cookies) {
      const key = cookieKey(cookie),
        fingerprint = cookieFingerprint(cookie);
      if (fingerprint && !sessionFingerprints.has(key))
        sessionFingerprints.set(key, fingerprint);
    }
    const present = cookies.length > 0;
    console.info(`[leetcode-account] login-session present=${present}`);
    return present;
  }
  function queueLoginCheck(delay = 600) {
    if (disposed || loggingOut) return;
    stopLoginCheck();
    loginTimer = setTimeout(() => {
      loginTimer = undefined;
      void checkLogin().catch(() => {
        if (!disposed && !loggingOut) {
          connectionError = "无法读取力扣登录会话，请点击检查登录状态重试";
          publish();
        }
      });
    }, delay);
    loginTimer.unref?.();
  }
  async function checkLogin(force = false) {
    if (disposed || loggingOut || syncing) return;
    if (!force && Date.now() < cooldownUntil) {
      loginCheckNeeded = false;
      return;
    }
    const initialEpoch = generation;
    if (!force && !(await hasLoginCookie())) {
      loginCheckNeeded = false;
      return;
    }
    if (disposed || loggingOut || initialEpoch !== generation) return;
    const epoch = generation;
    loginCheckNeeded = true;
    loginAttempts++;
    await verify();
    if (disposed || loggingOut || epoch !== generation) return;
    if (user && verified) {
      loginCheckNeeded = false;
      loginAttempts = 0;
      stopLoginCheck();
    } else if (await hasLoginCookie()) {
      if (!connectionError)
        connectionError = "检测到登录会话，但力扣接口尚未确认账号";
      if (loginAttempts < 5) {
        queueLoginCheck(Math.min(15000, 1000 * 2 ** (loginAttempts - 1)));
      } else {
        loginCheckNeeded = false;
        connectionError += "；请点击检查登录状态重试";
      }
      publish();
    } else {
      loginCheckNeeded = false;
    }
  }
  function snapshotFile(slug) {
    return path.join(
      storageDir,
      createHash("sha256").update(slug).digest("hex") + ".json",
    );
  }
  function pendingFile(slug) {
    return snapshotFile(slug).replace(/\.json$/, ".pending.json");
  }
  async function cachedPending(slug) {
    try {
      const value = JSON.parse(await readFile(pendingFile(slug), "utf8"));
      const age = Date.now() - Date.parse(value.startedAt);
      if (
        value.version !== 1 ||
        value.slug !== slug ||
        !Number.isFinite(age) ||
        age < 0 ||
        age > 30 * 60000 ||
        !Number.isInteger(value.total) ||
        value.total <= 0 ||
        value.total > 30000 ||
        !Array.isArray(value.seen) ||
        !value.seen.length ||
        value.seen.length > value.total ||
        value.seen.some(
          (s) => typeof s !== "string" || !/^[a-zA-Z0-9-]{1,180}$/.test(s),
        ) ||
        new Set(value.seen).size !== value.seen.length ||
        !Array.isArray(value.progress) ||
        value.progress.some(
          (p) =>
            !value.seen.includes(p.slug) || !["ac", "notac"].includes(p.status),
        ) ||
        new Set(value.progress.map((p) => p.slug)).size !==
          value.progress.length
      )
        return null;
      return value;
    } catch {
      return null;
    }
  }
  async function saveJson(file, value, epoch) {
    if (disposed || epoch !== generation) throw new Error("同步已取消");
    await mkdir(storageDir, { recursive: true });
    const temporary = file + ".tmp";
    await writeFile(temporary, JSON.stringify(value), "utf8");
    if (disposed || epoch !== generation) throw new Error("同步已取消");
    await rename(temporary, file);
  }
  // 同步题库与判题回写共用一个快照写队列，避免互相覆盖及共用临时文件。
  function persistSnapshot(base, epoch) {
    const task = snapshotWrites.then(async () => {
      if (disposed || epoch !== generation) return;
      const source = base || snapshot;
      if (!source || source.slug !== user?.slug) return;
      const progress = new Map(source.progress.map((p) => [p.slug, p.status]));
      for (const [slug, status] of judgedProgress)
        if (progress.get(slug) !== "ac") progress.set(slug, status);
      const next = {
        ...source,
        progress: [...progress].map(([slug, status]) => ({ slug, status })),
      };
      await saveJson(snapshotFile(source.slug), next, epoch);
      if (disposed || epoch !== generation) return;
      snapshot = next;
      publish();
    });
    snapshotWrites = task.catch(() => {});
    return task;
  }
  async function cached(slug) {
    try {
      const value = JSON.parse(await readFile(snapshotFile(slug), "utf8"));
      if (
        value.version !== 1 ||
        value.slug !== slug ||
        !Array.isArray(value.progress) ||
        !Number.isFinite(Date.parse(value.updatedAt)) ||
        [value.recentSince, value.fullUpdatedAt].some(date => date !== undefined &&
          (typeof date !== "string" || !Number.isFinite(Date.parse(date)) ||
            Date.parse(date) > Date.parse(value.updatedAt))) ||
        value.progress.some(
          (p) =>
            typeof p.slug !== "string" || !["ac", "notac"].includes(p.status),
        )
      )
        return null;
      return value;
    } catch {
      return null;
    }
  }
  async function graphql(query, variables = {}, signal) {
    const operation = query === USER_QUERY ? "account-check" : "progress-page";
    const csrf = (
      await accountSession.cookies.get({
        url: "https://leetcode.cn/",
        name: "csrftoken",
      })
    )[0]?.value;
    let response;
    try {
      // Confirm the account in the actual logged-in page first. This uses its
      // normal same-origin cookies/referrer; no session cookie is read by JS.
      if (query === USER_QUERY && loginWindow && !loginWindow.isDestroyed()) {
        const contents = loginWindow.webContents;
        if (
          typeof contents.executeJavaScript === "function" &&
          officialUrl(contents.getURL()) &&
          new URL(contents.getURL()).origin === "https://leetcode.cn"
        ) {
          let timer;
          try {
            const pageResponse = await Promise.race([
              contents.executeJavaScript(`(async () => {
                if (location.origin !== "https://leetcode.cn") throw new Error("Unexpected origin");
                const pair = document.cookie.split(";").map(value => value.trim()).find(value => value.startsWith("csrftoken="));
                const csrf = pair ? decodeURIComponent(pair.slice("csrftoken=".length)) : "";
                const response = await fetch("/graphql/", {
                  method: "POST", credentials: "include",
                  headers: {"Content-Type": "application/json", ...(csrf ? {"x-csrftoken": csrf} : {})},
                  body: ${JSON.stringify(JSON.stringify({ query: USER_QUERY }))},
                  signal: AbortSignal.timeout(10000)
                });
                const body = await response.json().catch(() => null);
                return {status: response.status, data: body?.data, hasErrors: Boolean(body?.errors?.length)};
              })()`),
              new Promise((_, reject) => {
                timer = setTimeout(
                  () => reject(new Error("Page account query timed out")),
                  15000,
                );
                timer.unref?.();
              }),
            ]);
            console.info(
              `[leetcode-account] page-account-check HTTP=${Number(pageResponse?.status) || "UNKNOWN"}`,
            );
            if (
              pageResponse?.status === 200 &&
              pageResponse.data &&
              !pageResponse.hasErrors
            )
              response = new Response(
                JSON.stringify({ data: pageResponse.data }),
                { status: 200 },
              );
          } catch {
            console.info(
              "[leetcode-account] page-account-check unavailable; checking shared session",
            );
          } finally {
            clearTimeout(timer);
          }
        }
      }
      if (!response)
        response = await accountSession.fetch("https://leetcode.cn/graphql/", {
          method: "POST",
          credentials: "include",
          redirect: "error",
          headers: {
            "Content-Type": "application/json",
            Referer: "https://leetcode.cn/problemset/",
            Origin: "https://leetcode.cn",
            ...(csrf ? { "x-csrftoken": csrf } : {}),
          },
          body: JSON.stringify({ query, variables }),
          signal: signal
            ? AbortSignal.any([signal, AbortSignal.timeout(25000)])
            : AbortSignal.timeout(25000),
        });
    } catch (cause) {
      const code = String(cause?.message || cause?.cause?.code || "").match(
        /\b(?:ERR_[A-Z_]+|ECONNRESET|ETIMEDOUT)\b/,
      )?.[0];
      console.warn(
        `[leetcode-account] ${operation} transport=${signal?.aborted ? "CANCELLED" : code || "FAILED"}`,
      );
      throw new Error(
        signal?.aborted
          ? "同步已取消"
          : `力扣账号接口连接失败${code ? `（${code}）` : ""}，请检查网络后重试`,
      );
    }
    console.info(`[leetcode-account] ${operation} HTTP=${response.status}`);
    if (response.status === 401) throw new Error("力扣登录已过期，请重新登录");
    if (response.status === 403 || response.status === 429) {
      const retry = response.headers.get("retry-after");
      const retryMs =
        retry && /^\d+$/.test(retry)
          ? Number(retry) * 1000
          : Date.parse(retry || "") - Date.now();
      cooldownUntil =
        Date.now() +
        Math.max(
          60000,
          Number.isFinite(retryMs) ? Math.min(retryMs, 86400000) : 0,
        );
      const denied = new Error(
        response.headers.get("cf-mitigated") === "challenge"
          ? "力扣要求安全验证，同步已暂停，请在验证登录窗口完成验证后继续"
          : "力扣暂时拒绝请求，同步已暂停，请稍后继续；如需安全验证请打开验证登录窗口",
      );
      denied.status = response.status;
      publish();
      throw denied;
    }
    if (!response.ok)
      throw new Error(`力扣请求失败（HTTP ${response.status}）`);
    let body;
    try {
      body = await response.json();
    } catch {
      throw new Error("力扣返回了非预期内容，请在登录窗口完成验证");
    }
    if (body.errors?.length || !body.data)
      throw new Error("力扣接口暂不可用，请稍后重试");
    return body.data;
  }
  async function verify() {
    if (verification) return verification;
    const epoch = generation;
    const pending = (async () => {
      try {
        const data = await graphql(USER_QUERY);
        if (disposed || epoch !== generation) {
          console.info(
            "[leetcode-account] account-check discarded=account-lifecycle-changed",
          );
          return;
        }
        const value = data.userStatus;
        if (!value || typeof value.isSignedIn !== "boolean") {
          console.warn(
            "[leetcode-account] account-check response=unexpected-user-status",
          );
          throw new Error("力扣账号接口返回异常");
        }
        console.info(
          `[leetcode-account] account-check signedIn=${value.isSignedIn}`,
        );
        if (!value.isSignedIn) {
          if (user) invalidate();
          verified = true;
          error = "";
          connectionError = "";
          publish();
          return;
        }
        const slug = value.userSlug || value.username;
        if (!slug || !value.username) throw new Error("力扣账号信息不完整");
        const changed = user?.slug !== slug;
        const previous = changed ? await cached(slug) : snapshot;
        const pending = changed ? await cachedPending(slug) : null;
        if (disposed || epoch !== generation) return;
        if (changed) {
          solutions.clear();
          notes?.clear();
          judgedProgress.clear();
          snapshot = previous;
          fullSyncRequired = false;
          resumeAvailable = Boolean(pending);
          fetched = pending?.seen.length || 0;
          total = pending?.total || 0;
        }
        user = { slug, username: value.username };
        verified = true;
        lastVerifiedAt = Date.now();
        connectionError = "";
        navigationError = "";
        // Polling detects success without reading the password or injecting page scripts.
        if (loginWindow && !loginWindow.isDestroyed()) loginWindow.close();
        await accountSession.cookies.flushStore();
      } catch (e) {
        if (disposed || epoch !== generation) return;
        verified = false;
        connectionError = e.message;
      }
    })();
    verification = pending;
    try {
      await pending;
    } finally {
      if (verification === pending) verification = undefined;
      if (!disposed && epoch === generation) publish();
    }
  }
  function login() {
    if (loginWindow && !loginWindow.isDestroyed()) {
      loginWindow.focus();
      return state();
    }
    error = "";
    connectionError = "";
    navigationError = "";
    loginAttempts = 0;
    loginWindow = new BrowserWindow({
      title: "登录力扣 · Gode Harness",
      width: 1000,
      height: 780,
      minWidth: 760,
      minHeight: 620,
      parent: getParent(),
      autoHideMenuBar: true,
      webPreferences: {
        session: accountSession,
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: true,
        webSecurity: true,
      },
    });
    const popup = loginWindow;
    popup.webContents.on("will-navigate", (event, url) => {
      if (!officialUrl(url)) event.preventDefault();
    });
    popup.webContents.on("will-redirect", (event, url) => {
      if (!officialUrl(url)) event.preventDefault();
    });
    popup.webContents.setWindowOpenHandler(({ url }) => {
      if (officialUrl(url))
        void popup.loadURL(url).catch((cause) => {
          if (abortedNavigation(cause) || popup.isDestroyed()) return;
          navigationError = "力扣登录页加载失败，请重试";
          publish();
        });
      return { action: "deny" };
    });
    popup.webContents.on("will-attach-webview", (event) =>
      event.preventDefault(),
    );
    popup.on("closed", () => {
      if (loginWindow === popup) {
        loginWindow = undefined;
        // Closing the official page must not drop an in-flight login check.
        if (!user && !loggingOut && !disposed) queueLoginCheck();
      }
    });
    popup.webContents.on("did-finish-load", () => {
      navigationError = "";
      publish();
      // Existing sessions and SPA navigations may not emit a new cookie event.
      if (!disposed && !loggingOut && loginAttempts === 0) queueLoginCheck();
    });
    popup.webContents.on(
      "did-fail-load",
      (_event, code, _description, _url, isMainFrame) => {
        if (code !== -3 && isMainFrame) {
          navigationError = `力扣登录页加载失败（${code}），请检查网络后重新打开`;
          publish();
        }
      },
    );
    void popup.loadURL("https://leetcode.cn/accounts/login/").catch((cause) => {
      if (abortedNavigation(cause) || popup.isDestroyed()) return;
      navigationError = "力扣登录页加载失败，请检查网络";
      publish();
    });
    queueLoginCheck();
    publish();
    return state();
  }
  async function waitProgress(signal) {
    signal.throwIfAborted();
    const wait = Math.max(0, lastProgressRequestAt + 3000 - Date.now());
    if (wait) await delay(wait, undefined, { signal });
    signal.throwIfAborted();
    lastProgressRequestAt = Date.now();
  }
  async function syncRecent(owner, epoch, abort) {
    // 旧版快照没有开始时间，首次快速同步向前重叠半小时以覆盖完整扫描期间。
    const since = snapshot.recentSince || new Date(Date.parse(snapshot.updatedAt) - 30 * 60000).toISOString();
    const startedAt = new Date().toISOString();
    const changes = await submissions.recentProgress({ slug: owner, generation: epoch }, {
      since,
      signal: abort.signal,
      beforePage: () => waitProgress(abort.signal),
      onPage(count) {
        if (disposed || epoch !== generation || owner !== user?.slug) return;
        fetched = count;
        publish();
      },
    });
    const identity = (await graphql(USER_QUERY, {}, abort.signal)).userStatus;
    if (!identity?.isSignedIn || (identity.userSlug || identity.username) !== owner) {
      verified = false;
      throw new Error("力扣账号已变化，请重新确认登录后同步");
    }
    if (disposed || epoch !== generation || owner !== user?.slug) return;
    const entries = new Map(snapshot.progress.map(p => [p.slug, p.status]));
    for (const [slug, status] of changes)
      if (entries.get(slug) !== "ac") entries.set(slug, status);
    await persistSnapshot({
      ...snapshot,
      fullUpdatedAt: snapshot.fullUpdatedAt || snapshot.updatedAt,
      updatedAt: new Date().toISOString(),
      // 保存本次开始时间，下次仍重读边界附近，避免遗漏同步期间的新提交。
      recentSince: startedAt,
      progress: [...entries].map(([slug, status]) => ({ slug, status })),
    }, epoch);
    if (disposed || epoch !== generation) return;
    fullSyncRequired = false;
    connectionError = "";
  }
  async function sync(forceFull = false) {
    if (syncing) return state();
    if (Date.now() < cooldownUntil)
      throw new Error(
        `力扣请求冷却中，请在 ${new Date(cooldownUntil).toLocaleTimeString()} 后继续同步`,
      );
    if (!verified || !user || Date.now() - lastVerifiedAt > 30000)
      await verify();
    if (!verified || !user)
      throw new Error(connectionError || "请先登录力扣账号");
    if (syncing) return state();
    const epoch = generation,
      owner = user.slug;
    const mode = forceFull || !snapshot ? "full" : "recent";
    const previousCounters = { fetched, total };
    const abort = new AbortController();
    controller = abort;
    syncing = true;
    syncMode = mode;
    fetched = total = 0;
    error = "";
    publish();
    void (async () => {
      try {
        if (mode === "recent") {
          await syncRecent(owner, epoch, abort);
          return;
        }
        const pending = await cachedPending(owner);
        if (disposed || epoch !== generation) return;
        const entries = new Map(
          pending?.progress.map((p) => [p.slug, p.status]) || [],
        );
        const seen = new Set(pending?.seen || []);
        let expected = pending?.total ?? null;
        const startedAt = pending?.startedAt || new Date().toISOString();
        fetched = seen.size;
        total = expected || 0;
        resumeAvailable = Boolean(pending);
        publish();
        while (expected === null || seen.size < expected) {
          abort.signal.throwIfAborted();
          await waitProgress(abort.signal);
          const data = await graphql(
            PROGRESS_QUERY,
            { skip: seen.size, limit: 100 },
            abort.signal,
          );
          const page = data.problemsetQuestionList;
          if (
            !page ||
            !Number.isInteger(page.total) ||
            page.total <= 0 ||
            page.total > 30000 ||
            !Array.isArray(page.questions)
          )
            throw new Error("力扣题目状态返回异常，已保留上次同步结果");
          if (expected === null) expected = page.total;
          if (expected !== page.total || !page.questions.length) {
            await unlink(pendingFile(owner)).catch(() => {});
            resumeAvailable = false;
            throw new Error("力扣题库发生变化，旧断点已失效，请重新同步");
          }
          for (const item of page.questions) {
            if (
              !item ||
              typeof item.titleSlug !== "string" ||
              !/^[a-zA-Z0-9-]{1,180}$/.test(item.titleSlug) ||
              seen.has(item.titleSlug)
            )
              throw new Error("题目状态分页异常，已保留上次同步结果");
            seen.add(item.titleSlug);
            const status = String(item.status ?? "NOT_STARTED").toUpperCase();
            if (["AC", "ACCEPTED"].includes(status))
              entries.set(item.titleSlug, "ac");
            else if (["TRIED", "NOTAC", "NOT_AC"].includes(status))
              entries.set(item.titleSlug, "notac");
            else if (!["NOT_STARTED", ""].includes(status))
              throw new Error("力扣题目状态格式已变化，请更新应用");
          }
          if (disposed || epoch !== generation) return;
          if (seen.size > expected) throw new Error("题目状态总数异常");
          await saveJson(
            pendingFile(owner),
            {
              version: 1,
              slug: owner,
              startedAt,
              total: expected,
              seen: [...seen],
              progress: [...entries].map(([slug, status]) => ({
                slug,
                status,
              })),
            },
            epoch,
          );
          fetched = seen.size;
          total = expected;
          resumeAvailable = true;
          publish();
        }
        // Verify identity again before committing, including logout in the official window.
        const identity = (await graphql(USER_QUERY, {}, abort.signal))
          .userStatus;
        if (
          !identity?.isSignedIn ||
          (identity.userSlug || identity.username) !== owner
        )
          throw new Error("力扣账号已变化，请重新登录并同步");
        for (const [slug, status] of judgedProgress) {
          if (entries.get(slug) !== "ac") entries.set(slug, status);
        }
        const completedAt = new Date().toISOString();
        const next = {
          version: 1,
          slug: owner,
          updatedAt: completedAt,
          fullUpdatedAt: completedAt,
          recentSince: startedAt,
          progress: [...entries].map(([slug, status]) => ({ slug, status })),
        };
        if (disposed || epoch !== generation) return;
        const temporary = pendingFile(owner);
        await persistSnapshot(next, epoch);
        if (disposed || epoch !== generation) return;
        resumeAvailable = false;
        fullSyncRequired = false;
        connectionError = "";
        await unlink(temporary).catch(() => {});
      } catch (e) {
        if (!disposed && epoch === generation) {
          if (e.fullSyncRequired) fullSyncRequired = true;
          error =
            (e.message || "同步失败，已保留上次结果") +
            (resumeAvailable && syncMode === "full"
              ? `；已保存 ${fetched}/${total} 道题目的读取进度`
              : "");
          if (e.status === 403 || e.status === 429) {
            loginCheckNeeded = false;
            stopLoginCheck();
          }
        }
      } finally {
        if (epoch === generation) {
          if (mode === "recent") {
            fetched = previousCounters.fetched;
            total = previousCounters.total;
          }
          syncing = false;
          syncMode = null;
          publish();
          if (loginCheckNeeded && Date.now() >= cooldownUntil)
            queueLoginCheck();
        }
      }
    })();
    return state();
  }
  async function logout() {
    loggingOut = true;
    stopLoginCheck();
    loginCheckNeeded = false;
    invalidate();
    sessionFingerprints.clear();
    loginWindow?.close();
    try {
      // Only clear this account partition, leaving workbench code and notes intact.
      await accountSession.clearStorageData();
      await accountSession.clearCache();
      await accountSession.cookies.flushStore();
      error = "";
      connectionError = "";
      navigationError = "";
    } finally {
      loggingOut = false;
      publish();
    }
    return state();
  }
  function cookieChanged(_event, cookie, _cause, removed) {
    if (disposed || loggingOut) return;
    if (
      cookie.name === "LEETCODE_SESSION" &&
      /(^|\.)leetcode\.cn$/.test(cookie.domain)
    ) {
      const key = cookieKey(cookie);
      // Chromium reports a replacement as removal(overwrite) followed by addition.
      // Neither an expiry refresh nor a server token rotation is a user logout.
      if (removed && _cause === "overwrite") return;
      if (!removed) {
        const fingerprint = cookieFingerprint(cookie);
        if (fingerprint && sessionFingerprints.get(key) === fingerprint) return;
        if (fingerprint) sessionFingerprints.set(key, fingerprint);
        if (verification || syncing || submissions?.isActive() || solutions.isActive() || notes?.isActive() || favorites?.isActive()) {
          loginCheckNeeded = true;
          console.info(
            "[leetcode-account] session-cookie updated; active account request retained",
          );
          return;
        }
      } else {
        sessionFingerprints.delete(key);
      }
      invalidate();
      // Wait for the site to create a login cookie before making API requests.
      loginCheckNeeded = !removed;
      loginAttempts = 0;
      if (!removed) queueLoginCheck();
    }
  }
  const currentAccount = () =>
    !disposed && !loggingOut && verified && user
      ? { slug: user.slug, generation }
      : null;
  const accountAccess = {
    accountSession,
    currentAccount,
    async verifyAccount() {
      if (disposed || loggingOut) throw new Error("力扣账号服务不可用");
      await verify();
      const identity = currentAccount();
      if (!identity) throw new Error(connectionError || "请先登录力扣账号");
      loginCheckNeeded = false;
      stopLoginCheck();
      return identity;
    },
    async confirmAccount(identity) {
      if (!loginCheckNeeded) return;
      await verify();
      const confirmed = currentAccount();
      if (
        !confirmed ||
        confirmed.slug !== identity.slug ||
        confirmed.generation !== identity.generation
      )
        throw new Error("力扣账号已变化，请确认登录账号后重新查询");
      loginCheckNeeded = false;
      stopLoginCheck();
    },
  };
  notes = createLeetcodeNotes({ ...accountAccess, journalPath: path.join(storageDir, "..", "learning", "note-writes.json") });
  favorites = createLeetcodeFavorites(accountAccess);
  submissions = createLeetcodeSubmissions({
    ...accountAccess,
    resolveProblemTitles,
    onJudged(slug, accepted, identity) {
      if (identity.generation !== generation || identity.slug !== user?.slug)
        return;
      connectionError = "";
      const previouslyAccepted = judgedProgress.get(slug) === "ac" ||
        snapshot?.progress.some(p => p.slug === slug && p.status === "ac");
      judgedProgress.set(slug, accepted || previouslyAccepted ? "ac" : "notac");
      publish();
      // 已有完整快照时回写；首次完整同步尚未结束时，由同步提交合并增量。
      if (snapshot) return persistSnapshot(null, generation);
    },
    onAccessError(message, status, identity, retryUntil = 0) {
      if (identity.generation !== generation || identity.slug !== user?.slug)
        return;
      connectionError = message;
      if (status === 401) verified = false;
      if (status === 403 || status === 429) {
        cooldownUntil = Math.max(cooldownUntil, Date.now() + 60000, retryUntil);
        loginCheckNeeded = false;
        stopLoginCheck();
      }
      publish();
    },
  });
  accountSession.cookies.on("changed", cookieChanged);
  return {
    learningIdentity: () => currentAccount(),
    practiceProgress(slugs) {
      if (!currentAccount()) throw new Error("力扣账号已变化，请重新查询推荐");
      const current = state();
      const requested = new Set(slugs);
      return {
        signedIn: true,
        complete: Boolean(snapshot),
        updatedAt: current.updatedAt,
        statuses: Object.fromEntries(current.progress.filter(p => requested.has(p.slug)).map(p => [p.slug, p.status])),
      };
    },
    favorite(action, params) {
      if (disposed || loggingOut) throw new Error("力扣账号服务暂不可用，请稍后重试");
      return favorites.request(action, params);
    },
    solution(action, params) {
      if (disposed || loggingOut) throw new Error("力扣账号服务暂不可用，请稍后重试");
      return solutions.request(action, params);
    },
    note(action, params, signal) {
      if (disposed || loggingOut) throw new Error("力扣账号服务暂不可用，请稍后重试");
      return notes.request(action, params, signal);
    },
    submission: (action, params) => submissions.request(action, params),
    async request(action) {
      if (disposed) throw new Error("账号服务已关闭");
      if (loggingOut) throw new Error("正在退出力扣账号，请稍后重试");
      switch (action) {
        case "status":
          if (
            !syncing &&
            Date.now() >= cooldownUntil &&
            !loginTimer &&
            !verification &&
            !loginCheckNeeded &&
            (!loginWindow || loginWindow.isDestroyed())
          ) {
            if (!verified && (await hasLoginCookie())) await checkLogin();
            else if (!verified || Date.now() - lastVerifiedAt > 30000)
              await verify();
          }
          return state();
        case "confirm-login":
          stopLoginCheck();
          loginAttempts = 0;
          await checkLogin(true);
          if (user && verified) {
            cooldownUntil = 0;
            publish();
          }
          if (!user && verified)
            error = "尚未检测到登录，请先在力扣页面完成登录";
          return state();
        case "login":
          return login();
        case "sync":
          return sync();
        case "sync-full":
          return sync(true);
        case "logout":
          return logout();
        default:
          throw new Error("不支持的账号操作");
      }
    },
    dispose() {
      solutions.dispose();
      notes.dispose();
      favorites.dispose();
      submissions.dispose();
      disposed = true;
      stopLoginCheck();
      invalidate();
      accountSession.cookies.removeListener("changed", cookieChanged);
      loginWindow?.close();
    },
  };
}

module.exports = { createLeetcodeAccount, officialUrl };
