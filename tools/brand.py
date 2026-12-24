#!/usr/bin/env python3
"""Put this fork's name, id and logo into a checkout just before it is built.

The repository keeps upstream's names, so its new versions merge cleanly. Credits, addresses and file format marks
that name AbsentMotion stay as they are.
"""
import os
import re
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
OLD = "AbsentMotion"
KEEP = [
    r"[Bb]ased on AbsentMotion by the AbsentMotion authors",
    r"https?://[^\s\"'<>)]*", r"\$COMMUNITY_OWNER/AbsentMotion-Community", r"Comett1225/AbsentMotion[A-Za-z-]*",
    r"AbsentMotion backup 1", r"AbsentMotion tool v2", r"AbsentMotion update v1", r"AbsentMotion cut-out", r"AbsentMotion layers",
    r"Palette\.AbsentMotion", r"val AbsentMotion = ", r"AbsentMotion\.copy", r"base: Palette = AbsentMotion",
    r'"AbsentMotion" to AbsentMotion', r'LookCard\(settings, "AbsentMotion"', r"The AbsentMotion authors",
]
SHOWN = [
    r'Text\(L?"AbsentMotion"', r'title = "AbsentMotion"', r'- AbsentMotion"', r'\?: "AbsentMotion"', r'ifEmpty \{ "AbsentMotion" \}',
    r'DeskNotify\.show\("AbsentMotion"', r'TrayIcon\(image, "AbsentMotion"', r'"AbsentMotion (?:project|scene)"', r'"AbsentMotion engine"',
    r'AM_DESCRIPTION "AbsentMotion', r'SetDescription\(L"AbsentMotion"', r'Iso\(L"AbsentMotion"', r'(?:Installing|open|add|no|allow) AbsentMotion',
    r'L"AbsentMotion could', r'VALUE "(?:ProductName|FileDescription)", "AbsentMotion',
]
FOLDERS = r"(?:Documents|Music|DCIM|Movies|Pictures|Downloads?)/AbsentMotion"
TEXT = (".kt", ".kts", ".cpp", ".h", ".in", ".xml", ".ps1", ".manifest", ".md", ".txt", ".rc", ".cmake", ".properties", ".json")
PLACES = ["shared/kotlin", "shared/cpp", "shared/res", "shared/assets/help", "shared/assets/tutorial", "android/src/main", "android/src/debug",
          "android/src/foss", "android/build.gradle.kts", "pc/src/main", "pc/src/standins", "pc/native", "pc/build.gradle.kts", "windows"]
MARK = "\ue000"


def read_brand():
    out = {}
    with open(os.path.join(ROOT, "brand/brand.properties"), encoding="utf-8") as f:
        for line in f:
            if "=" in line and not line.startswith("#"):
                k, v = line.rstrip("\n").split("=", 1)
                out[k.strip()] = v.strip()
    return out


def rebrand(text, shown_everywhere, name, slug):
    held = []

    def hold(match, value=None):
        held.append(match.group(0) if value is None else value)
        return f"{MARK}{len(held) - 1}{MARK}"

    for rule in KEEP:
        text = re.sub(rule, hold, text)
    text = re.sub(FOLDERS, lambda m: m.group(0).replace(OLD, slug), text)
    for rule in SHOWN:
        text = re.sub(rule, lambda m: m.group(0).replace(OLD, name), text, flags=re.M)
    text = text.replace(OLD, name if shown_everywhere else slug)
    text = re.sub(rf"\b([Aa])n (?={re.escape(name)}|{re.escape(slug)})", r"\1 ", text)
    for i in range(len(held) - 1, -1, -1):
        text = text.replace(f"{MARK}{i}{MARK}", held[i])
    return text


def main():
    brand = read_brand()
    name, slug = brand["name"], brand["slug"]
    files = subprocess.run(["git", "-C", ROOT, "ls-files", "-z", *PLACES], capture_output=True, check=True).stdout.decode().split("\0")
    changed = 0
    for rel in files:
        path = os.path.join(ROOT, rel)
        if not rel.endswith(TEXT) or not os.path.isfile(path) or rel.startswith("windows/signpath"):
            continue
        with open(path, encoding="utf-8", newline="") as f:
            before = f.read()
        after = rebrand(before, rel.endswith(".xml") and "/res" in rel or "/assets/" in rel, name, slug)
        if rel == "android/build.gradle.kts":
            after = after.replace('else "app.absentmotion"', f'else "{brand["androidId"]}"')
            after = after.replace(f'else "{slug}"\n', f'else "{name}"\n', 1)
        if rel in ("windows/setup/build.ps1", "windows/setup/CMakeLists.txt"):
            after = after.replace("{5B0E7A52-3C1F-4D8E-9A6B-2F4C8D1E7A30}", brand["windowsUpgradeCode"])
        if after != before:
            with open(path, "w", encoding="utf-8", newline="") as f:
                f.write(after)
            changed += 1
    path = os.path.join(ROOT, "version.properties")
    with open(path, encoding="utf-8", newline="") as f:
        version = f.read()
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(re.sub(r"versionName=.*", f"versionName={brand['versionName']}", version))
    icon = os.path.join(ROOT, "windows/AbsentMotion.ico")
    if os.path.exists(icon):
        os.replace(icon, os.path.join(ROOT, f"windows/{slug}.ico"))
    with open(os.path.join(ROOT, "NOTICE"), encoding="utf-8") as f:
        notice = f.read()
    path = os.path.join(ROOT, "shared/assets/licenses.txt")
    with open(path, encoding="utf-8") as f:
        licences = f.read()
    if "Based on AbsentMotion by the AbsentMotion authors" not in licences:
        with open(path, "w", encoding="utf-8") as f:
            title = f"{name}: CREDITS".upper()
            f.write(f"{title}\n{'=' * len(title)}\n\n{notice}\n\n{licences}")
    print(f"{name}: {changed} files")


if __name__ == "__main__":
    sys.exit(main())
