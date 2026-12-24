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
            adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "xml", DEVICE_DIR + "/shot.xml", "--ei", "frame", frame)
            time.sleep(7)
            shot = subprocess.run(perf_bench.ADB + ["exec-out", "screencap", "-p"], capture_output=True).stdout
            (out / ("%02d.png" % n)).write_bytes(shot)
            print("%02d %s frame %d" % (n, effect, frame), flush=True)
            n += 1


if __name__ == "__main__":
    main()
