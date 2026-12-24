#!/usr/bin/env python3
"""Photographs the preview of each of the fork's own effects in a debug build on a device or emulator."""
import sys
import time
from pathlib import Path

from heavy_bench import DEVICE_DIR, added, put
from perf_bench import PKG, adb

HERE = Path(__file__).resolve().parent / "fork_effects"
EFFECTS = ["schizomax", "breakcore", "strobe", "fireaura", "neonaura", "liveoutline", "blobtrack", "fabric", "hitpresets", "grade"]

# Effects on top of each other, to see that drawing what lies below only once changes the time and not the picture.
STACKED = {
    "tracks": "blobtrack blobtrack",
    "aura": "liveoutline fireaura",
    "looks": "deepglow autoshake ascii",
    "shaken-glow": "autoshake deepglow",
    "many": "deepglow autoshake ascii blobtrack blobtrack liveoutline fireaura",
    "builtin": "glow turbulentdisplace deepglow gaussianblur neonaura",
    "tiled": "tiles rgbsplit deepglow blobtrack",
    "colors": "schizomax breakcore softglow strobe liveoutline",
}


def scene(effect, picture):
    return ('<scene title="%s" width="1080" height="1080" fps="30" totalTime="3000" bgcolor="#ff202028">'
            '<media uri="file://%s/%s" type="image/png" width="480" height="480"/>'
            '<shape id="1" label="a" startTime="0" endTime="2999" fillType="media" mediaFillMode="fill" s=".rect" fillImage="file://%s/%s">'
            '<transform><location value="540,560,0"/></transform><property name="size" type="vec2" value="430,430"/>'
            '%s</shape></scene>') % (effect, DEVICE_DIR, picture, DEVICE_DIR, picture, '<effect id="absent.%s"/>' % effect if effect != "none" else "")


def main():
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    for name in ("cut.png", "full.png"):
        put(HERE / name, name)
    if "times" in sys.argv:
        return times(out)
    if "stacks" in sys.argv:
        return times(out, {name: "".join(added(e) for e in effects.split()) for name, effects in STACKED.items()})
    lines = []
    for effect in ["none"] + EFFECTS:
        picture = "cut.png" if effect in ("fireaura", "neonaura", "liveoutline") else "full.png"
        xml = out / (effect + ".xml")
        xml.write_text(scene(effect, picture))
        put(xml, effect + ".xml")
        for frame in (3, 24):
            lines.append("%s/%s.xml %d shot-%02d 480" % (DEVICE_DIR, effect, frame, len(lines)))
    (out / "batch.txt").write_text("\n".join(lines) + "\n")
    put(out / "batch.txt", "batch.txt")
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "batch", DEVICE_DIR + "/batch.txt")
    log = ""
    until = time.time() + 240
    while time.time() < until and "batch done" not in log and "FATAL" not in log:
        time.sleep(3)
        log = adb("logcat", "-d", "-s", "AMTest", "AndroidRuntime")
    print(log[-3000:], flush=True)
    for n in range(len(lines)):
        adb("pull", "/sdcard/Android/data/%s/files/shot-%02d.png" % (PKG, n), out / ("%02d.png" % n))
    times(out)
    cutouts(out)


def times(out, cases=None):
    """Every effect of ours, the glow and a few popular ones: the time of a frame and its picture, exactly as exported and in the quick preview at two sizes."""
    one = lambda name: added(name)
    alone = {name: one(name) for name in ["deepglow", "autoshake"] + EFFECTS + ["glow", "gaussianblur", "directionalblur", "rgbsplit", "turbulentdisplace", "tiles", "outline"]}
    alone["both"] = one("deepglow") + one("autoshake")
    alone["by-hand"] = one("bumpmap2") + one("noise") + one("sharpen")  # what the woven look took before there was an effect for it
    alone.update({"set-" + str(kind): '<effect id="absent.hitpresets"><property name="kind" type="float" value="%d"/></effect>' % kind for kind in (0, 6, 14, 15, 17)})
    over = '</shape><shape id="2" label="b" startTime="0" endTime="2999" fillType="color" s=".rect"><transform><location value="540,540,0"/></transform><fillColor value="#ffffffff"/><property name="size" type="vec2" value="540,540"/><effect id="absent.backdrop"><property name="mask" type="bool" value="false"/></effect>'
    changed = '<effect id="absent.grade">%s</effect>' % "".join('<property name="%s" type="float" value="%s"/>' % v for v in (("exposure", 0.3), ("shadows", 0.4), ("temperature", 0.3), ("vibrance", 0.5), ("allDark", 0.2), ("blueHue", 0.4)))
    alone.update({"grade-changed": changed, "grade-over-all": over + changed, "color-chain-over-all": over + "".join(one(e) for e in ("exposure", "highlightshadow", "temperature", "coloradjust", "hsl"))})
    cases = cases or alone
    lines = []
    for name, effects in cases.items():
        picture = "cut.png" if name in ("fireaura", "neonaura", "liveoutline", "outline", "aura") else "full.png"
        xml = out / ("time-%s.xml" % name)
        xml.write_text(scene("deepglow", picture).replace('<effect id="absent.deepglow"/>', effects))
        put(xml, xml.name)
        lines += ["%s/%s 10 full-%s 480" % (DEVICE_DIR, xml.name, name), "%s/%s 10 quick-%s 480 quick" % (DEVICE_DIR, xml.name, name),
                  "%s/%s 10 small-%s 270 quick" % (DEVICE_DIR, xml.name, name)]
    (out / "times.txt").write_text("\n".join(lines) + "\n")
    put(out / "times.txt", "times.txt")
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "batch", DEVICE_DIR + "/times.txt")
    log = ""
    until = time.time() + 420
    while time.time() < until and "batch done" not in log and "FATAL" not in log:
        time.sleep(3)
        log = adb("logcat", "-d", "-s", "AMTest", "AndroidRuntime")
    spent = {}
    for line in log.splitlines():
        if ": still " in line:
            words = line.split(": still ")[1].split()
            spent.setdefault(words[0], []).append(words[-1].split("=")[-1])
        elif "still" not in line:
            print(line[33:240])
    for name in cases:
        print("%-20s full %-10s quick 480: %-28s 270: %s" % (name, *(" ".join(spent.get(k + name, ["?"])) for k in ("full-", "quick-", "small-"))), flush=True)
    print("\n".join(line[33:200] for line in adb("logcat", "-d", "-s", "AMEngine").splitlines()), flush=True)
    for n, name in enumerate(cases):
        for row, kind in enumerate(("full-", "quick-", "small-")):
            adb("pull", "/sdcard/Android/data/%s/files/%s%s.png" % (PKG, kind, name), out / ("%02d.png" % (n * 3 + row)))


def cutouts(out):
    """Removes the background of a picture of two birds: by itself, with a tap on the right bird and with one on the left."""
    put(HERE / "two.jpg", "two.jpg")
    made = "/sdcard/Android/data/%s/files/bgremove.png" % PKG
    for name, at in (("auto", None), ("right", "0.76,0.85"), ("left", "0.27,0.85")):
        adb("shell", "am", "force-stop", PKG)
        adb("logcat", "-c")
        adb("shell", "rm", "-f", made)
        adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "bgremove", DEVICE_DIR + "/two.jpg", "--ei", "runs", 1,
            *(("--es", "at", "'%s'" % at) if at else ()))
        log = ""
        until = time.time() + 60
        while time.time() < until and "bgremove " not in log and "bgremove failed" not in log:
            time.sleep(2)
            log = adb("logcat", "-d", "-s", "AMTest")
        print("cutout %s: %s" % (name, "\n    ".join(line[33:260] for line in log.splitlines() if "AMTest" in line) or "no answer"), flush=True)
        adb("pull", made, out / ("cutout-%s.png" % name))


if __name__ == "__main__":
    main()
