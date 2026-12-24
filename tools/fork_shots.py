#!/usr/bin/env python3
"""Photographs the preview of each of the fork's own effects in a debug build on a device or emulator."""
import subprocess
import sys
import time
from pathlib import Path

import perf_bench
from perf_bench import DEVICE_DIR, PKG, adb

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
    adb("shell", "mkdir", "-p", DEVICE_DIR)
    for name in ("cut.png", "full.png"):
        adb("push", HERE / name, "%s/%s" % (DEVICE_DIR, name))
    n = 0
    for effect in ["none"] + EFFECTS:
        picture = "cut.png" if effect in ("fireaura", "neonaura", "liveoutline") else "full.png"
        xml = out / "scene.xml"
        xml.write_text(scene(effect, picture))
        adb("push", xml, DEVICE_DIR + "/shot.xml")
        for frame in (3, 24):
            adb("shell", "am", "force-stop", PKG)
            adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "xml", DEVICE_DIR + "/shot.xml", "--ei", "frame", frame)
            time.sleep(12)
            shot = subprocess.run(perf_bench.ADB + ["exec-out", "screencap", "-p"], capture_output=True).stdout
            (out / ("%02d.png" % n)).write_bytes(shot)
            print("%02d %s frame %d" % (n, effect, frame), flush=True)
            n += 1
    cutouts(out)


def cutouts(out):
    """Removes the background of a picture of two birds: by itself, with a tap on the right bird and with one on the left."""
    adb("push", HERE / "two.jpg", DEVICE_DIR + "/two.jpg")
    for name, at in (("auto", None), ("right", "0.76,0.85"), ("left", "0.27,0.85")):
        adb("shell", "am", "force-stop", PKG)
        adb("logcat", "-c")
        adb("shell", "rm", "-f", DEVICE_DIR + "/bgremove.png")
        adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "bgremove", DEVICE_DIR + "/two.jpg", "--ei", "runs", 1,
            *(("--es", "at", "'%s'" % at) if at else ()))
        log = ""
        until = time.time() + 60
        while time.time() < until and "bgremove " not in log and "bgremove failed" not in log:
            time.sleep(2)
            log = adb("logcat", "-d", "-s", "AMTest")
        print("cutout %s: %s" % (name, "\n    ".join(line[33:260] for line in log.splitlines() if "AMTest" in line) or "no answer"), flush=True)
        adb("pull", DEVICE_DIR + "/bgremove.png", out / ("cutout-%s.png" % name))


if __name__ == "__main__":
    main()
