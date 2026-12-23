export function readStored<T>(key: string, fallback: T): T {
  try {
    const value = localStorage.getItem(`gode.workbench.${key}`);
    return value ? (JSON.parse(value) as T) : fallback;
  } catch {
    return fallback;
  }
}

export function writeStored(key: string, value: unknown): boolean {
  try {
    localStorage.setItem(`gode.workbench.${key}`, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}
