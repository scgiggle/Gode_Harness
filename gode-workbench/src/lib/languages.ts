/** 仅提供显示与语法映射；可用语言始终以当前题目的官方模板为准。 */
const metadata: Record<string, { label: string; file: string; editor: string }> = {
  cpp: { label: "C++", file: "solution.cpp", editor: "cpp" },
  java: { label: "Java", file: "Solution.java", editor: "java" },
  python3: { label: "Python3", file: "solution.py", editor: "python" },
  python: { label: "Python", file: "solution.py", editor: "python" },
  javascript: { label: "JavaScript", file: "solution.js", editor: "javascript" },
  typescript: { label: "TypeScript", file: "solution.ts", editor: "typescript" },
  csharp: { label: "C#", file: "Solution.cs", editor: "csharp" },
  c: { label: "C", file: "solution.c", editor: "c" },
  golang: { label: "Go", file: "solution.go", editor: "go" },
  kotlin: { label: "Kotlin", file: "solution.kt", editor: "kotlin" },
  swift: { label: "Swift", file: "solution.swift", editor: "swift" },
  rust: { label: "Rust", file: "solution.rs", editor: "rust" },
  ruby: { label: "Ruby", file: "solution.rb", editor: "ruby" },
  php: { label: "PHP", file: "solution.php", editor: "php" },
  dart: { label: "Dart", file: "solution.dart", editor: "dart" },
  scala: { label: "Scala", file: "solution.scala", editor: "scala" },
  elixir: { label: "Elixir", file: "solution.ex", editor: "elixir" },
  erlang: { label: "Erlang", file: "solution.erl", editor: "plaintext" },
  racket: { label: "Racket", file: "solution.rkt", editor: "scheme" },
  cangjie: { label: "Cangjie", file: "solution.cj", editor: "plaintext" },
  mysql: { label: "MySQL", file: "solution.sql", editor: "sql" },
  mssql: { label: "MS SQL Server", file: "solution.sql", editor: "sql" },
  oraclesql: { label: "Oracle", file: "solution.sql", editor: "sql" },
  postgresql: { label: "PostgreSQL", file: "solution.sql", editor: "pgsql" },
  pythondata: { label: "Pandas", file: "solution.py", editor: "python" },
  bash: { label: "Bash", file: "solution.sh", editor: "shell" },
};
export const isLanguageSlug = (value: unknown): value is string =>
  typeof value === "string" && /^[a-z][a-z0-9_+-]{0,49}$/.test(value);
const info = (language: string) => Object.hasOwn(metadata, language) ? metadata[language] : undefined;
export const languageLabel = (language: string) => info(language)?.label ?? language;
export const languageFileName = (language: string) => info(language)?.file ?? `solution.${isLanguageSlug(language) ? language : "txt"}`;
export const editorLanguage = (language: string) => info(language)?.editor ?? "plaintext";

export function availableLanguages(templates: Record<string, string>, names: readonly { slug: string; name: string }[] = []) {
  const entries = Object.entries(templates).filter(([slug, code]) => isLanguageSlug(slug) && typeof code === "string");
  const labels = new Map(names.filter(item => isLanguageSlug(item.slug) && typeof item.name === "string").map(item => [item.slug, item.name.trim()]));
  // 旧详情缓存没有名称列表，使用稳定的常见语言顺序，不依赖旧 Map 的遍历顺序。
  const ordered = new Set([...(names.length ? names.map(item => item.slug) : Object.keys(metadata)), ...entries.map(([slug]) => slug)]);
  const supported = new Set(entries.map(([slug]) => slug));
  return [...ordered].filter(slug => supported.has(slug)).map(value => ({ value, label: labels.get(value) || languageLabel(value) }));
}
export function selectLanguage(options: readonly { value: string }[], preferred: string) {
  return options.some(option => option.value === preferred) ? preferred : options[0]?.value ?? preferred;
}

/** 旧版 .python 保存的是 Python3。使用独立的 codes.v2 存储，旧记录保留作备份。 */
export function migrateLegacyPythonCodes(codes: Record<string, string>) {
  const migrated = { ...codes };
  for (const [key, value] of Object.entries(codes)) {
    if (!key.endsWith(".python")) continue;
    const next = key + "3";
    if (!Object.hasOwn(migrated, next)) migrated[next] = value;
    delete migrated[key];
  }
  return migrated;
}
