#!/usr/bin/env python3
"""Seeks and plays in a long project in a debug build and prints what the work log says: new video pictures, waits, kept frames."""
import subprocess
import sys
import time
from pathlib import Path

from heavy_bench import DEVICE_DIR, added, put
from perf_bench import PKG, adb

LENGTH = 150


def video(path, seconds, size="1920x1080", gop=300, more=()):
    if not path.exists():
        # Few key frames, as in recordings of a screen or a game.
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=%s:rate=60" % size, "-f", "lavfi", "-i", "sine=frequency=330:sample_rate=48000",
                        "-t", str(seconds), "-pix_fmt", "yuv420p", "-c:v", "libx264", "-preset", "veryfast", "-crf", "30", "-g", str(gop), "-keyint_min", str(gop), "-sc_threshold", "0", *more,
                        "-c:a", "aac", "-shortest", str(path)], check=True)
    return path


def scene(name, seconds, clips, effects=()):
    body = "".join('<media uri="file://%s/%s" type="video/mp4" width="1920" height="1080" duration="%d"/>' % (DEVICE_DIR, n, s * 1000000) for n, s in clips.items())
    at = 0
    for k, (n, s) in enumerate(clips.items()):
        body += ('<shape id="%d" startTime="%d" endTime="%d" fillType="media" fillVideo="file://%s/%s" outTime="%d" mediaFillMode="fill" s=".rect"><transform><location value="540,540,0"/></transform>'
                 '<property name="size" type="vec2" value="960,540"/>%s</shape>' % (k + 1, at * 1000, (at + s) * 1000 - 1, DEVICE_DIR, n, s * 1000, "".join(added(e) for e in effects)))
        at += s
    return '<scene title="%s" width="1080" height="1080" fps="60" totalTime="%d" bgcolor="#ff000000">%s</scene>' % (name, seconds * 1000, body)


def run(work, name, xml, steps, limit, hide=False, stop="steps done", keep_log=False):
    path = work / (name + ".xml")
    path.write_text(xml)
    put(path, name + ".xml")
    adb("shell", "am", "force-stop", PKG)
    if not keep_log:
        adb("shell", "run-as", PKG, "rm", "-f", "files/worklog.txt")
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity", "--es", "onboarding", "done", "--es", "xml", "%s/%s.xml" % (DEVICE_DIR, name), "--es", "benchsteps", "'%s'" % steps)
    until = time.time() + limit
    log = ""
    while time.time() < until and stop not in log and "FATAL EXCEPTION" not in log:
        time.sleep(3)
        log = adb("logcat", "-d", "-s", "AMBench", "AMProxy", "AMVideo", "AMEngine", "AndroidRuntime")
        if hide and "step hide" in log:
            hide = False
            adb("shell", "input", "keyevent", "HOME")
            time.sleep(3)
            adb("shell", "am", "send-trim-memory", PKG, "BACKGROUND")
            time.sleep(3)
            adb("shell", "am", "start", "-n", PKG + "/app.absentmotion.MainActivity")
    for line in log.splitlines():
        if ": " in line and any(tag in line for tag in ("AMBench", "AMProxy", "AMVideo", "AMEngine", "AndroidRuntime")) and "\tat " not in line:
            print("    " + line[6:18] + " " + line.split(": ", 1)[-1][:220], flush=True)
    for line in adb("shell", "run-as", PKG, "cat", "files/worklog.txt").splitlines():
        if any(word in line for word in ("played", "prepar", "found again", "copy", "copies", "closed at")):
            print("    log: " + line.split("; Project:")[0][:700], flush=True)


def main():
    work, label = Path(sys.argv[1]), sys.argv[2]
    work.mkdir(parents=True, exist_ok=True)
    which = sys.argv[3] if len(sys.argv) > 3 else "user"
    long = video(work / "long.mp4", LENGTH)
    # Small enough for a machine without a video chip, so that what is measured is the app and not the decoder.
    small = video(work / "small.mp4", LENGTH, "640x360")
    other = video(work / "other.mp4", 40, "1280x720")
    # A key picture that needs the ones before it, as some cameras and editors write them.
    opened = video(work / "open.mp4", 40, "640x360", 120, ("-x264-params", "open-gop=1:bframes=3"))
    for file in (long, small, other, opened):
        put(file, file.name)
    seeks = ", ".join("at %d, wait 1500, play 2500, wait 800" % at for at in (63000, 98000, 31000, 121000))
    fresh = lambda: adb("shell", "run-as", PKG, "rm", "-rf", "cache/proxies")
    if which != "keep":
        for name in ("small", "long"):
            fresh()
            print("%s: another project is opened first and its videos ask for copies, then the %s one" % (label, name), flush=True)
            run(work, "first", scene("first", 40, {"other.mp4": 40}), "wait 2500", 60)
            run(work, "plain", scene("plain", LENGTH, {name + ".mp4": LENGTH}), "wait 1000, play 2500, " + seeks + ", copies 100000, " + seeks, 220)
        print("%s: key pictures of open groups" % label, flush=True)
        run(work, "opened", scene("opened", 40, {"open.mp4": 40}), "at 13000, wait 1500, play 2000, wait 500, at 27000, wait 1500, play 2000", 60)
    if which == "live":
        return
    print("%s: an effect on all of it, a seek and a sound" % label, flush=True)
    run(work, "effect", scene("effect", 40, {"other.mp4": 40}, ["deepglow"]), "copies 120000, at 5000, wait 15000, at 6000, wait 4000, at 20000, wait 5000, sound, wait 5000, sound, wait 5000, at 5000, wait 1000, play 2000", 240)
    print("%s: the app is hidden and shown again, then killed and the project opened again" % label, flush=True)
    xml = scene("again", 40, {"other.mp4": 40}, ["deepglow"])
    run(work, "again", xml, "wait 20000, hide, wait 20000, wait 8000", 120, hide=True)
    run(work, "again", xml, "wait 4000, wait 5000", 60, keep_log=True)
    print("%s: killed while a copy is being made" % label, flush=True)
    fresh()
    run(work, "half", scene("half", LENGTH, {"long.mp4": LENGTH}), "wait 200000", 90, stop="part 1")
    run(work, "half", scene("half", LENGTH, {"long.mp4": LENGTH}), "wait 8000", 60, keep_log=True)


if __name__ == "__main__":
    main()
