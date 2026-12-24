#!/usr/bin/env python3
"""Photographs the preview of each of the fork's own effects in a debug build on a device or emulator."""
import sys
import time
from pathlib import Path

from heavy_bench import DEVICE_DIR, added, put
from perf_bench import PKG, adb

HERE = Path(__file__).resolve().parent / "fork_effects"
EFFECTS = ["schizomax", "breakcore", "strobe", "fireaura", "neonaura", "liveoutline", "blobtrack"]


def scene(effect, picture):
    return ('<scene title="%s" width="1080" height="1080" fps="30" totalTime="3000" bgcolor="#ff202028">'
            '<media uri="file://%s/%s" type="image/png" width="480" height="480"/>'
            '<shape id="1" label="a" startTime="0" endTime="2999" fillType="media" mediaFillMode="fill" s=".rect" fillImage="file://%s/%s">'
            '<transform><location value="540,560,0"/></transform><property name="size" type="vec2" value="430,430"/>'
            '%s</shape></scene>') % (effect, DEVICE_DIR, picture, DEVICE_DIR, picture, '<effect id="absent.%s"/>' % effect if effect != "none" else "")


def main():
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    if "times" in sys.argv:
        return times(out)
    for name in ("cut.png", "full.png"):
        put(HERE / name, name)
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


def times(out):
    """How long one frame of Deep Glow takes with other settings and sizes, without any video."""
    glow = lambda blur, *more: '<effect id="absent.deepglow"><property name="style" type="float" value="1"/><property name="blur" type="float" value="%s"/>%s</effect>' % (blur, "".join(more))
    cases = {"none": "", "shake": added("autoshake"), "blur0": glow(0), "blur6": glow(6), "blur30": glow(30), "blur60": glow(60), "blur300": glow(300),
             "outside0": glow(60, '<property name="outside" type="float" value="0"/>'), "both": added("deepglow") + added("autoshake")}
    lines = []
    for name, effects in cases.items():
        xml = out / ("time-%s.xml" % name)
        xml.write_text(scene("deepglow", "full.png").replace('<effect id="absent.deepglow"/>', effects))
        put(xml, xml.name)
        for width in (1080, 480, 240, 60) if name in ("blur0", "blur60") else (480,):
            lines.append("%s/%s 10 time-%s-%d %d" % (DEVICE_DIR, xml.name, name, width, width))
    (out / "times.txt").write_text("\n".join(lines) + "\n")
    put(out / "times.txt", "times.txt")
    adb("logcat", "-c")
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "batch", DEVICE_DIR + "/times.txt")
    log = ""
    until = time.time() + 240
    while time.time() < until and "batch done" not in log:
        time.sleep(3)
        log = adb("logcat", "-d", "-s", "AMTest")
    print(log, flush=True)
    print(adb("logcat", "-d", "-s", "AMEngine", "skia", "AbsentMotion")[-3000:], flush=True)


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
