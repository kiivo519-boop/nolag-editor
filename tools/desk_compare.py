#!/usr/bin/env python3
"""Draws the same projects with this version and with an older one and tells how the pictures and the times differ.

desk_compare.py [COMMIT | times:COMMIT | export]   export: one second with Motion Blur written as a video; times: leaves the pictures out; without a commit only Motion Blur is compared, with every moment drawn on its own and as now
"""
import base64, io, os, re, shutil, subprocess, sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
TESTS = ["PicturesTest", "CutsTimingTest", "ExportTimingTest"]
OUT = Path("/tmp/desk-compare")
SHOW = int(os.environ.get("AM_SHOW", "4"))


def gradle(tree, test, name, **env):
    folder = OUT / name
    folder.mkdir(parents=True, exist_ok=True)
    done = subprocess.run(["timeout", "900", "xvfb-run", "-a", "./gradlew", "--no-daemon", "-q", "test", "-x", "nativeBuild", "--tests", f"app.absentmotion.pc.{test}", "--rerun"],
                          cwd=tree / "pc", env={**os.environ, "AM_PICTURES": str(folder), **env}, capture_output=True, text=True)
    text = ""
    for f in (tree / "pc/build/test-results/test").glob(f"*{test.split('.')[0]}.xml"):
        text += f.read_text(errors="replace")
    if done.returncode:
        print(name, test, "failed\n", "\n".join(l for l in (done.stdout + done.stderr).splitlines() if not l.lstrip().startswith("at "))[:2500], flush=True)
        for crash in (tree / "pc").glob("hs_err_pid*.log"):
            said = crash.read_text(errors="replace")
            print(said[:1200], said[said.find("Native frames"):][:3500], sep="\n...\n", flush=True)
            crash.unlink()
    return text


def times(text):
    return {m[1]: float(m[2]) for m in re.finditer(r"PICTURE\t(.+?)\t([\d.]+)", text)}


def old_tree(commit):
    tree = ROOT.parent / "before"
    git = lambda *a, cwd=ROOT: subprocess.run(["git", *a], cwd=cwd, check=True, stdout=subprocess.DEVNULL)
    git("worktree", "add", "-f", "--detach", str(tree), commit)
    git("submodule", "update", "--init", "--recursive", "-q", cwd=tree)
    (tree / "third_party/skia").parent.mkdir(exist_ok=True)
    if not (tree / "third_party/skia").exists():
        (tree / "third_party/skia").symlink_to(ROOT / "third_party/skia")
    folder = "pc/src/test/kotlin/app/absentmotion/pc"
    for name in TESTS:
        shutil.copy(ROOT / folder / f"{name}.kt", tree / folder / f"{name}.kt")
    built = subprocess.run("linux/build.sh 2>&1 | grep -v warning: | tail -20", shell=True, cwd=tree, capture_output=True, text=True)
    print(built.stdout[-1500:], flush=True)
    return tree


def show(title, a, b):
    """Both whole, and both close by where they differ most."""
    soft = [np.asarray(i.filter(ImageFilter.BoxBlur(3)), np.float32) for i in (a, b)]
    y, x = np.unravel_index(np.abs(soft[0] - soft[1]).max(axis=2).argmax(), soft[0].shape[:2])
    print(f"  {title}: most at {x},{y} of {a.width}x{a.height}")
    side = 48
    left, top = min(max(x - side // 2, 0), a.width - side), min(max(y - side // 2, 0), a.height - side)
    sheet = Image.new("RGB", (4 * 360 + 18, 640), "white")
    for i, picture in enumerate((a, b)):
        sheet.paste(picture.resize((360, 640)), (i * 366, 0))
        sheet.paste(picture.crop((left, top, left + side, top + side)).resize((360, 360), Image.NEAREST), ((i + 2) * 366, 0))
    data = io.BytesIO()
    sheet.save(data, "JPEG", quality=70)
    print(f"SHEET {title} {base64.b64encode(data.getvalue()).decode()}")


def compare(before, now, was, takes):
    rows = []
    for f in sorted((OUT / before).glob("*.png")):
        g = OUT / now / f.name
        if not g.exists():
            rows.append((999, 999, f.stem, None, None))
            continue
        a, b = Image.open(f).convert("RGB"), Image.open(g).convert("RGB")
        x, y = np.asarray(a, np.float32), np.asarray(b, np.float32)
        # What the eye would see: single pixels that differ by a rounding are smoothed away.
        soft = [np.asarray(i.filter(ImageFilter.BoxBlur(3)), np.float32) for i in (a, b)]
        rows.append((float(np.abs(soft[0] - soft[1]).max()), float(np.abs(x - y).mean()), f.stem, a, b))
    missing = [g.stem for g in (OUT / now).glob("*.png") if not (OUT / before / g.name).exists()]
    key = {re.sub(r"[^A-Za-z0-9]+", "-", k): k for k in was}
    rows.sort(key=lambda r: -r[0])
    same = [r for r in rows if r[0] < 1.5]
    print(f"\n{before} -> {now}: {len(rows)} pictures, {len(same)} the same, only now: {', '.join(missing) or 'none'}")
    for most, mean, name, *_ in rows:
        k = key.get(name, name)
        if most >= 1.5 or name.startswith("blur-"):
            print(f"  {name:45} most {most:6.1f}  mean {mean:6.2f}   {was.get(k, 0):8.1f} -> {takes.get(k, 0):8.1f} ms")
    a, b = sum(was.values()), sum(takes.values())
    print(f"  all together {a:.0f} -> {b:.0f} ms")
    for most, mean, name, a, b in rows[:SHOW]:
        if a and most >= 3:
            show(name, a, b)


def lines(text, starts):
    for line in text.splitlines():
        line = line.split("<![CDATA[")[-1]
        if line.startswith(starts):
            print("   ", line[:260], flush=True)


if sys.argv[1:] == ["export"]:
    for fx in ("motionblur,autoshake", "motionblur,autoshake,deepglow"):
        for name, env in (("now", {}), ("each", {"AM_BLUR_SAMPLES": "1"}), ("now", {})):
            print(f"\nExport, {name}", flush=True)
            lines(gradle(ROOT, "ExportTimingTest.wholeExport", "timing", AM_TIMING="1", AM_TIMING_SECONDS="1", AM_TIMING_EFFECTS=fx, **env), "WHOLE")
    sys.exit()
pictures = not (len(sys.argv) > 1 and sys.argv[1].startswith("times:"))
if pictures:
    each = times(gradle(ROOT, "PicturesTest", "each", AM_BLUR_SAMPLES="1", AM_PICTURES_ONLY="blur"))
    now = times(gradle(ROOT, "PicturesTest", "now"))
    compare("each", "now", each, {k: v for k, v in now.items() if k in each})
if len(sys.argv) > 1:
    tree = old_tree(sys.argv[1].removeprefix("times:"))
    if pictures:
        before = times(gradle(tree, "PicturesTest", "before"))
        compare("before", "now", before, now)
    timing = {"AM_TIMING": "1", "AM_TIMING_SECONDS": "4"}
    for name, where in (("before", tree), ("now", ROOT), ("before again", tree), ("now again", ROOT)):
        print(f"\nCuts, {name}", flush=True)
        lines(gradle(where, "CutsTimingTest", "timing", **timing), "CUTS")
    for fx in ("motionblur,autoshake,deepglow", "blur,glow,vignette,rgbsplit"):
        for name, where in (("before", tree), ("now", ROOT)):
            print(f"\nExport with {fx}, {name}", flush=True)
            lines(gradle(where, "ExportTimingTest", "timing", AM_TIMING_EFFECTS=fx, **timing), ("export path now", "whole export", "scene "))
