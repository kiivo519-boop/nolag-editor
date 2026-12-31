#!/usr/bin/env python3
"""Plays a short edit with heavy effects in a debug build on a device or emulator and prints the preview's speed."""
import argparse
import json
import subprocess
import sys
import time
from pathlib import Path

from perf_bench import PKG, adb, make_video, video_layer
import perf_bench

SECONDS = 6
# The app's own folder: a folder that adb makes on the shared storage before the first start is closed to the app.
DEVICE_DIR = "/data/data/%s/files/bench" % PKG
STACKS = {
    "tracks": ["blobtrack", "blobtrack"],
    "aura": ["liveoutline", "fireaura"],
    "looks": ["deepglow", "autoshake", "ascii"],
    "clean": [],
    "cuts": [],  # no effects at all, only a clip cut into thirty pieces
    "slowcuts": [],  # the same in six pieces, which a slow decoder can keep up with
    "user": ["deepglow", "autoshake"],
    "many": ["deepglow", "autoshake", "ascii", "blobtrack", "blobtrack", "liveoutline", "fireaura"],
    "heavy": ["autoshake", "glow", "directionalblur", "chromaticzoomblur", "turbulentdisplace", "rgbsplit"],
}


def put(path, name):
    adb("push", path, "/data/local/tmp/" + name)
    adb("shell", "chmod 644 /data/local/tmp/%s; run-as %s sh -c 'mkdir -p files/bench && cp /data/local/tmp/%s files/bench/%s'" % (name, PKG, name, name))
    size = adb("shell", "run-as", PKG, "stat", "-c", "%s", "files/bench/" + name).strip()
    if size != str(Path(path).stat().st_size):
        sys.exit("cannot give the app %s: %s" % (name, size))


def added(name):
    """An effect as the app adds it: a parameter that means something else when it is missing is written out."""
    params = json.loads((Path(__file__).resolve().parent.parent / "shared/assets/effects" / (name + ".json")).read_text())["params"]
    values = "".join('<property name="%s" type="float" value="%s"/>' % (p["id"], float(p["default"])) for p in params if "legacyDefault" in p and isinstance(p["default"], (int, float)))
    return '<effect id="absent.%s">%s</effect>' % (name, values)


def scene(stack, name, size, fps=30):
    effects = "".join(added(e) for e in STACKS[stack])
    layer = video_layer(0, name, *size).replace("</shape>", effects + "</shape>").replace("480,270", "1080,1920").replace(perf_bench.DEVICE_DIR, DEVICE_DIR)
    if stack in ("cuts", "slowcuts"):
        pieces = 30 if stack == "cuts" else 6
        piece = SECONDS * 1000 // pieces
        layer = "".join('''<shape id="%d" startTime="%d" endTime="%d" fillType="media" fillVideo="file://%s/%s" inTime="%d" outTime="%d" mediaFillMode="fill" s=".rect">
<transform><location value="540,960,0"/></transform><property name="size" type="vec2" value="1080,1920"/></shape>''' % (
            k + 1, k * piece, (k + 1) * piece - 1, DEVICE_DIR, name, k * 1933 % 5500, k * 1933 % 5500 + piece) for k in range(pieces))
    media = '<media uri="file://%s/%s" type="video/mp4" width="%d" height="%d" duration="%d" fps="30"/>' % (DEVICE_DIR, name, *size, SECONDS * 1000000)
    return ('<scene title="%s" width="1080" height="1920" fps="%d" totalTime="%d" bgcolor="#ff000000">%s%s</scene>' % (stack, fps, SECONDS * 1000, media, layer))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("work", type=Path)
    parser.add_argument("--label", required=True)
    parser.add_argument("--stacks", nargs="+", default=list(STACKS), choices=list(STACKS))
    parser.add_argument("--waits", type=int, nargs="+", default=[0])
    parser.add_argument("--fps", type=int, default=30, help="the project's rate; a low one shows whether prepared frames keep up on a screen that repaints slowly")
    args = parser.parse_args()
    args.work.mkdir(parents=True, exist_ok=True)
    perf_bench.LENGTH = SECONDS * 1000
    make_video(args.work / "silent.mp4", 1080, 1920, 30, "testsrc2")
    # With a sound, as clips have: play waits until it is open.
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(args.work / "silent.mp4"), "-f", "lavfi", "-i", "sine=frequency=330:sample_rate=48000",
                    "-c:v", "copy", "-c:a", "aac", "-shortest", str(args.work / "heavy.mp4")], check=True)
    put(args.work / "heavy.mp4", "heavy.mp4")
    for stack in args.stacks:
        for wait in args.waits:
            xml = args.work / "heavy.xml"
            xml.write_text(scene(stack, "heavy.mp4", (1080, 1920), args.fps))
            put(xml, "heavy.xml")
            adb("shell", "am", "force-stop", PKG)
            adb("logcat", "-c")
            adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "xml", DEVICE_DIR + "/heavy.xml",
                "--ei", "bench", SECONDS - 1, "--ei", "benchwait", wait)
            until = time.time() + 150 + wait
            stuck = time.time() + 45 if wait >= 60 else until
            log = ""
            while time.time() < until and '"phase":"play"' not in log:
                time.sleep(2)
                log = adb("logcat", "-d", "-s", "AMBench", "AMCache", "AMProxy", "AMVideo")
                if time.time() > stuck and "background" not in log:
                    stuck = until
                    adb("root")
                    time.sleep(3)
                    pid = adb("shell", "pidof", PKG).strip()
                    for again in range(2):
                        print("    nothing prepared yet, the threads:")
                        for part in adb("shell", "debuggerd", "-b", pid).split("\n\n"):
                            if any(name in part for name in ("am-engine", "am-render", "Engine", "engine")) and "sysTid" in part:
                                print("\n".join("      " + line[:200] for line in part.splitlines()[:45]), flush=True)
                        time.sleep(4)
            if wait:
                time.sleep(15)  # the round of preparation that the playing cut short reports itself
                log = adb("logcat", "-d", "-s", "AMBench", "AMCache", "AMProxy", "AMVideo")
            found = [json.loads(line[line.index("{"):]) for line in log.splitlines() if "AMBench" in line and "{" in line]
            for line in log.splitlines():
                if any(tag in line for tag in ("AMCache", "AMProxy", "AMVideo")) and "\tat " not in line:
                    print("    " + line[6:18] + " " + line.split(": ", 1)[-1][:200], flush=True)
            if not found:
                print("%s %s wait %d: no result" % (args.label, stack, wait))
                print(adb("logcat", "-d", "-t", "60", "*:W"), flush=True)
            for r in found:
                print("%s %s wait %d %s: %.1f fps, frame %.0f ms (p95 %.0f), shown %d of %d, prepared %d" % (
                    args.label, stack, wait, r["phase"], r["previewFps"], r["renderP50"], r["renderP95"], r["distinct"], r["advanced"], r.get("prepared", 0)), flush=True)
                print("    the interface: %d repaints in %.1f s, a repaint %.0f ms (p95 %.0f), of it drawing %.0f, sync %.0f, graphics %.0f" % (
                    r.get("uiFrames", 0), r["seconds"], *(r.get(k) or 0 for k in ("uiP50", "uiP95", "uiDrawP50", "uiSyncP50", "uiGpuP50"))), flush=True)
            if found and not any(r["distinct"] for r in found):
                pid = adb("shell", "pidof", PKG).strip()
                print("    nothing shown:\n" + "\n".join("      " + line[6:240] for line in adb("logcat", "-d", "--pid=" + pid, "*:I").splitlines()[-60:]), flush=True)
            for line in adb("shell", "run-as", PKG, "cat", "files/worklog.txt").splitlines()[-14:]:
                if any(word in line for word in ("played", "preparing", "closed at")):
                    print("    log: " + line[:300], flush=True)
            if wait == args.waits[-1]:
                (args.work / ("%s-%s.png" % (args.label, stack))).write_bytes(screen())


def screen():
    return subprocess.run(perf_bench.ADB + ["exec-out", "screencap", "-p"], capture_output=True).stdout


if __name__ == "__main__":
    main()
