const fs = require("node:fs");
const path = require("node:path");
const { randomUUID, createHash } = require("node:crypto");

// 只保存哈希与时间，不保存笔记正文或 Cookie。先落盘，再发送 mutation。
function createNoteWriteJournal(file) {
  let rows;
  const receiptKey = (key, fingerprint) => createHash("sha256").update(key + ":" + fingerprint).digest("hex");
  function load() {
    if (rows) return;
    try {
      const data = JSON.parse(fs.readFileSync(file, "utf8"));
      if (data.version !== 1 || !data.rows || Array.isArray(data.rows) || typeof data.rows !== "object" ||
          Object.entries(data.rows).some(([key, value]) => !/^[a-f0-9]{64}$/.test(key) ||
            !/^[a-f0-9]{64}$/.test(value?.fingerprint) || !Number.isSafeInteger(value.startedAt) ||
            (value.state === "confirmed" && (typeof value.noteId !== "string" || value.noteId.length > 160))))
        throw new Error("invalid journal");
      rows = data.rows;
    } catch (error) {
      if (!file || error.code === "ENOENT") rows = {};
      else throw new Error("笔记写入确认记录无法读取，请保留文件并检查磁盘，暂不发起保存");
    }
  }
  function change(next) {
    if (file) {
      const temp = file + "." + randomUUID() + ".tmp";
      try {
        fs.mkdirSync(path.dirname(file), { recursive: true });
        fs.writeFileSync(temp, JSON.stringify({ version: 1, rows: next }), { encoding: "utf8", flush: true });
        fs.renameSync(temp, file);
      } catch {
        try { fs.unlinkSync(temp); } catch {}
        throw new Error("笔记写入确认记录无法保存，请检查磁盘空间；保存结果未确认时请先核对");
      }
    }
    rows = next;
  }
  return {
    has(key) { load(); return Object.hasOwn(rows, key); },
    pending(key) { load(); return rows[key] ? { ...rows[key] } : undefined; },
    begin(key, fingerprint) { load(); change({ ...rows, [key]: { fingerprint, startedAt: Date.now() } }); },
    receipt(key, fingerprint) { load(); return rows[receiptKey(key, fingerprint)]; },
    confirm(key, fingerprint, noteId) {
      load(); const next = { ...rows }; delete next[key];
      next[receiptKey(key, fingerprint)] = { fingerprint, startedAt: Date.now(), state: "confirmed", noteId };
      change(next);
    },
    acknowledge(key) { load(); if (!Object.hasOwn(rows, key)) return; const next = { ...rows }; delete next[key]; change(next); },
  };
}
module.exports = { createNoteWriteJournal };
