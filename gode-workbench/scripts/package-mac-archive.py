"""在 Windows 上直接组装 Mac ZIP，保留官方归档中的 Unix 权限和符号链接。

不在 NTFS 上解压 Mac Framework，因此不会把 symlink 变成普通文件。
这不是 Apple 签名、公证或真机运行测试的替代品。
"""
import argparse
import copy
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import plistlib
import posixpath
import shutil
import stat
import tarfile
import time
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent.parent
CACHE = ROOT / "node_modules" / ".cache" / "desktop-downloads"
APP = "Gode Harness.app"
RESOURCES = APP + "/Contents/Resources/"


def digest(file):
    with open(file, "rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def download(url, filename, checksum):
    CACHE.mkdir(parents=True, exist_ok=True)
    file = CACHE / filename
    if file.exists() and digest(file) == checksum:
        return file
    partial = file.with_name(file.name + ".partial")
    for attempt in range(3):
        try:
            print(f"[mac] Downloading {filename}", flush=True)
            request = urllib.request.Request(url, headers={"User-Agent": "Gode-Harness-Build/0.1"})
            with urllib.request.urlopen(request, timeout=120) as source, open(partial, "wb") as target:
                shutil.copyfileobj(source, target, length=1024 * 1024)
            if digest(partial) != checksum:
                raise ValueError(f"SHA256 mismatch: {filename}")
            os.replace(partial, file)
            return file
        except Exception:
            if attempt == 2:
                raise
            time.sleep(1)


def info(name, mode=stat.S_IFREG | 0o644):
    entry = zipfile.ZipInfo(name, time.localtime()[:6])
    entry.create_system = 3
    entry.compress_type = zipfile.ZIP_DEFLATED
    entry.external_attr = mode << 16
    if stat.S_ISDIR(mode):
        entry.external_attr |= 0x10
    return entry


def rename(name):
    parts = name.split("/")
    for i, part in enumerate(parts):
        if part == "Electron.app":
            parts[i] = APP
        elif part.startswith("Electron Helper") or part.startswith("Electron Login Helper"):
            parts[i] = part.replace("Electron", "Gode Harness", 1)
    if len(parts) >= 2 and parts[-1] == "Electron" and parts[-2] == "MacOS":
        parts[-1] = "Gode Harness"
    return "/".join(parts)


def patched_plist(name, data, version):
    value = plistlib.loads(data)
    if name == "Electron.app/Contents/Info.plist":
        value.update(CFBundleExecutable="Gode Harness", CFBundleName="Gode Harness",
                     CFBundleDisplayName="Gode Harness", CFBundleIdentifier="com.gode.harness.workbench",
                     CFBundleShortVersionString=version, CFBundleVersion=version,
                     CFBundleIconFile="gode.icns", LSApplicationCategoryType="public.app-category.developer-tools")
        value.pop("ElectronAsarIntegrity", None)
    else:
        bundle_name = PurePosixPath(name).parts[-3]
        if not bundle_name.startswith("Electron") or not bundle_name.endswith(".app"):
            return data
        # 官方 Electron 的 Helper plist 不一定声明 CFBundleExecutable，依据包名补全。
        executable = bundle_name[:-4].replace("Electron", "Gode Harness", 1)
        suffix = "".join(c.lower() for c in executable.replace("Gode Harness", "") if c.isalnum())
        value.update(CFBundleExecutable=executable, CFBundleName=executable,
                     CFBundleDisplayName=executable, CFBundleIdentifier="com.gode.harness.workbench." + (suffix or "helper"),
                     CFBundleShortVersionString=version, CFBundleVersion=version)
    return plistlib.dumps(value)


def write_electron(out, archive, version):
    with zipfile.ZipFile(archive) as source:
        for old in source.infolist():
            name = old.filename
            if not name.startswith("Electron.app/"):
                if name.rstrip("/") in {"LICENSE", "LICENSES.chromium.html", "version"}:
                    out.writestr(info(RESOURCES + "licenses/electron/" + name), source.read(old))
                continue
            if name in {"Electron.app/Contents/Resources/default_app.asar", "Electron.app/Contents/Resources/electron.icns"}:
                continue
            # 重命名使应用和 Helper 的签名失效，由首次打开脚本在 Mac 上重新作本地签名。
            if "/_CodeSignature/" in name and "/Electron Framework.framework/" not in name:
                continue
            new = copy.copy(old)
            new.filename = rename(name)
            new.create_system = 3
            new.compress_type = zipfile.ZIP_DEFLATED
            mode = old.external_attr >> 16
            if stat.S_ISLNK(mode):
                target = rename(source.read(old).decode("utf8"))
                out.writestr(new, target)
            elif name.endswith("/Info.plist") and "/Electron Framework.framework/" not in name:
                out.writestr(new, patched_plist(name, source.read(old), version))
            else:
                with source.open(old) as src, out.open(new, "w", force_zip64=True) as dst:
                    shutil.copyfileobj(src, dst, 1024 * 1024)


def write_runtime(out, archive):
    with tarfile.open(archive, "r:gz") as source:
        for member in source:
            parts = PurePosixPath(member.name).parts
            if ".." in parts or member.name.startswith("/"):
                raise ValueError("Unsafe runtime path")
            if len(parts) < 2:
                continue
            name = RESOURCES + "runtime/" + "/".join(parts[1:])
            if member.isdir():
                out.writestr(info(name.rstrip("/") + "/", stat.S_IFDIR | member.mode), b"")
            elif member.issym():
                target = member.linkname
                resolved = posixpath.normpath(posixpath.join(posixpath.dirname(name), target))
                if target.startswith("/") or not resolved.startswith(RESOURCES + "runtime/"):
                    raise ValueError(f"Runtime symlink escapes bundle: {name}")
                out.writestr(info(name, stat.S_IFLNK | member.mode), target)
            elif member.isfile() or member.islnk():
                with source.extractfile(member) as src, out.open(info(name, stat.S_IFREG | member.mode), "w", force_zip64=True) as dst:
                    shutil.copyfileobj(src, dst, 1024 * 1024)
            else:
                raise ValueError(f"Unexpected runtime entry: {member.name}")


FIRST_OPEN = '''#!/bin/bash
set -euo pipefail
HERE="$(cd -- "$(dirname -- "$0")" && pwd)"
APP="$HERE/Gode Harness.app"
if [ ! -d "$APP" ] || [ "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$APP/Contents/Info.plist")" != "com.gode.harness.workbench" ]; then
  echo "未找到同目录的 Gode Harness.app，请先完整解压。"
  exit 1
fi
echo "正在为此未签名应用建立本机 ad-hoc 签名；不修改系统安全设置。"
/usr/bin/xattr -dr com.apple.quarantine "$APP" 2>/dev/null || true
/usr/bin/codesign --force --deep --sign - --entitlements "$APP/Contents/Resources/entitlements.mac.plist" "$APP"
/usr/bin/codesign --verify --deep --strict "$APP"
/usr/bin/open "$APP"
echo "完成。后续可直接打开 Gode Harness.app，也可将它移到 Applications。"
'''


def verify(file, arch):
    with zipfile.ZipFile(file) as package:
        names = package.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate ZIP entries")
        main = APP + "/Contents/MacOS/Gode Harness"
        java = RESOURCES + "runtime/Contents/Home/bin/java"
        for name in (main, java):
            entry = package.getinfo(name)
            if not (entry.external_attr >> 16) & 0o111:
                raise ValueError(f"Executable permissions missing: {name}")
            with package.open(name) as binary:
                header = binary.read(8)
            expected = 0x0100000C if arch == "arm64" else 0x01000007
            if header[:4] != b"\xcf\xfa\xed\xfe" or int.from_bytes(header[4:8], "little") != expected:
                raise ValueError(f"Mach-O architecture mismatch: {name}")
        links = {e.filename: package.read(e).decode("utf8") for e in package.infolist()
                 if stat.S_ISLNK(e.external_attr >> 16)}
        existing = {name.rstrip("/") for name in names}
        for name, target in links.items():
            resolved = posixpath.normpath(posixpath.join(posixpath.dirname(name), target))
            # Framework 的 Versions/Current 本身也是链接，逐段解析所有父目录链接。
            for _ in range(40):
                if not resolved.startswith(APP + "/"):
                    raise ValueError(f"Symlink escapes app: {name}")
                parts = resolved.split("/")
                for length in range(1, len(parts) + 1):
                    prefix = "/".join(parts[:length])
                    if prefix in links:
                        resolved = posixpath.normpath(posixpath.join(posixpath.dirname(prefix), links[prefix], *parts[length:]))
                        break
                else:
                    break
            else:
                raise ValueError(f"Symlink cycle: {name}")
            if resolved not in existing:
                raise ValueError(f"Broken symlink: {name} -> {target}")
        if package.testzip() is not None:
            raise ValueError("ZIP CRC check failed")
        metadata = plistlib.loads(package.read(APP + "/Contents/Info.plist"))
        assert metadata["CFBundleIdentifier"] == "com.gode.harness.workbench"
        identifiers = set()
        for name in names:
            if name.endswith(".app/Contents/Info.plist"):
                bundle = plistlib.loads(package.read(name))
                executable = name[:-len("Info.plist")] + "MacOS/" + bundle["CFBundleExecutable"]
                if executable not in names:
                    raise ValueError(f"Bundle executable missing: {executable}")
                if bundle["CFBundleIdentifier"] in identifiers:
                    raise ValueError(f"Duplicate bundle identifier: {name}")
                identifiers.add(bundle["CFBundleIdentifier"])
        assert RESOURCES + "app.asar" in names
        assert RESOURCES + "backend/app.jar" in names
        return metadata.get("LSMinimumSystemVersion", "unknown")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--version", required=True)
    parser.add_argument("--asar", type=Path, required=True)
    parser.add_argument("--arch", nargs="+", choices=["arm64", "x64"], required=True)
    args = parser.parse_args()
    electron = json.loads((ROOT / "scripts/electron-mac.json").read_text("utf8"))
    release = ROOT / "release"
    release.mkdir(exist_ok=True)
    for arch in args.arch:
        item = electron[arch]
        framework = download(f'https://github.com/electron/electron/releases/download/v{electron["version"]}/{item["archive"]}', item["archive"], item["sha256"])
        manifest = json.loads((ROOT / f"scripts/java-runtime-darwin-{arch}.json").read_text("utf8"))
        runtime = download(manifest["url"], manifest["archive"], manifest["sha256"])
        output = release / f"Gode-Harness-{args.version}-macOS-{arch}-unsigned.zip"
        partial = output.with_suffix(".zip.partial")
        print(f"[mac] Packaging {arch}: preserving Mach-O files, Unix modes and symlinks", flush=True)
        with zipfile.ZipFile(partial, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6, allowZip64=True) as out:
            write_electron(out, framework, args.version)
            write_runtime(out, runtime)
            for target, source in {
                "app.asar": args.asar,
                "backend/app.jar": ROOT / "node_modules/.cache/desktop-runtime/backend/app.jar",
                "gode.icns": ROOT / "desktop-assets/icon.icns",
                "entitlements.mac.plist": ROOT / "desktop-assets/entitlements.mac.plist",
                "java-runtime.json": ROOT / f"scripts/java-runtime-darwin-{arch}.json",
            }.items():
                with open(source, "rb") as src, out.open(info(RESOURCES + target), "w", force_zip64=True) as dst:
                    shutil.copyfileobj(src, dst, 1024 * 1024)
            out.writestr(info("首次打开.command", stat.S_IFREG | 0o755), FIRST_OPEN.encode("utf8"))
            instructions = f'''Gode Harness {args.version} · macOS {arch}

适用芯片：{"Apple Silicon（M1/M2/M3/M4 等）" if arch == "arm64" else "Intel"}。
请完整解压，保留 Gode Harness.app 和“首次打开.command”在同一目录。
这是从 Windows 交叉组装的未签名测试版，尚未经过 Mac 真机运行验证，也没有 Apple 公证。

首次启动：运行“首次打开.command”，为这个应用建立本机签名并打开。
如 macOS 阻止脚本，可打开终端，输入 bash 和一个空格，再拖入“首次打开.command”，按回车。
脚本仅处理同目录且标识为 com.gode.harness.workbench 的应用，不关闭系统 Gatekeeper，不要求 sudo。
之后可将 .app 移到 Applications，直接打开。

内置 Java 后端，无需安装 Java/Node/IDEA。模型地址、Key 和模型名称在设置中填写。
数据位于 ~/Library/Application Support/Gode Harness，不包含开发者账号和配置。
Cmd+Q 完全退出；关闭窗口后可点击 Dock 图标恢复。
如果希望原生 DMG，请在 Mac 源码目录运行 npm run desktop:dist:mac -- --{arch}。
'''
            out.writestr(info("使用说明.txt"), instructions.encode("utf8"))
        minimum = verify(partial, arch)
        os.replace(partial, output)
        (output.with_suffix(".zip.sha256")).write_text(digest(output) + "  " + output.name + "\n", encoding="utf8")
        print(f"[mac] Verified {output.name}; minimum macOS {minimum}; bytes={output.stat().st_size}", flush=True)


if __name__ == "__main__":
    main()
