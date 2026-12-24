#!/usr/bin/env python3
"""Plays a short edit with heavy effects in a debug build on a device or emulator and prints the preview's speed."""
import argparse
import json
import sys
import time
from pathlib import Path

from perf_bench import DEVICE_DIR, PKG, adb, make_video, video_layer
import perf_bench

SECONDS = 6
STACKS = {
    "clean": [],
    "shake": ["autoshake", "rgbsplit", "directionalblur"],
    "heavy": ["autoshake", "glow", "directionalblur", "chromaticzoomblur", "turbulentdisplace", "rgbsplit"],
}


def scene(stack, name, size):
    effects = "".join('<effect id="absent.%s"/>' % e for e in STACKS[stack])
    layer = video_layer(0, name, *size).replace("</shape>", effects + "</shape>").replace("480,270", "1080,1920")
    media = '<media uri="file://%s/%s" type="video/mp4" width="%d" height="%d" duration="%d" fps="30"/>' % (DEVICE_DIR, name, *size, SECONDS * 1000000)
    return ('<scene title="%s" width="1080" height="1920" fps="30" totalTime="%d" bgcolor="#ff000000">%s%s</scene>' % (stack, SECONDS * 1000, media, layer))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("work", type=Path)
    parser.add_argument("--label", required=True)
    parser.add_argument("--waits", type=int, nargs="+", default=[0])
    args = parser.parse_args()
    args.work.mkdir(parents=True, exist_ok=True)
    perf_bench.LENGTH = SECONDS * 1000
    make_video(args.work / "heavy.mp4", 1080, 1920, 30, "testsrc2")
    adb("shell", "mkdir", "-p", DEVICE_DIR)
    adb("push", args.work / "heavy.mp4", DEVICE_DIR + "/heavy.mp4")
    for stack in STACKS:
        for wait in args.waits:
            xml = args.work / "heavy.xml"
            xml.write_text(scene(stack, "heavy.mp4", (1080, 1920)))
            adb("push", xml, DEVICE_DIR + "/heavy.xml")
            adb("shell", "am", "force-stop", PKG)
            adb("logcat", "-c")
            adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "xml", DEVICE_DIR + "/heavy.xml",
                "--ei", "bench", SECONDS - 1, "--ei", "benchwait", wait)
            until = time.time() + 150 + wait
            log = ""
            while time.time() < until and not log.rstrip().endswith("done"):
                time.sleep(2)
                log = adb("logcat", "-d", "-s", "AMBench")
            found = [json.loads(line[line.index("{"):]) for line in log.splitlines() if "{" in line]
            if not found:
                print("%s %s wait %d: no result" % (args.label, stack, wait))
                print(adb("logcat", "-d", "-t", "60", "*:E"), file=sys.stderr)
            for r in found:
                print("%s %s wait %d %s: %.1f fps, frame %.0f ms (p95 %.0f), shown %d of %d" % (
                    args.label, stack, wait, r["phase"], r["previewFps"], r["renderP50"], r["renderP95"], r["distinct"], r["advanced"]), flush=True)
            if wait == args.waits[-1]:
                (args.work / ("%s-%s.png" % (args.label, stack))).write_bytes(screen())


def screen():
    import subprocess
    return subprocess.run(perf_bench.ADB + ["exec-out", "screencap", "-p"], capture_output=True).stdout


if __name__ == "__main__":
    main()
