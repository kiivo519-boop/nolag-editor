#!/usr/bin/env python3
"""Talks to an installed desktop app the way an AI app does: starts it with --mcp and edits a project, first with the
window closed, then the project that is open in the window.

mcp_try.py APP DATA_FOLDER PICTURES_FOLDER SCENE_TO_OPEN
"""
import base64
import json
import os
import subprocess
import sys
import threading
import time
from pathlib import Path

APP, DATA, SHOTS, SCENE = sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3]), sys.argv[4]


class Client:
    def __init__(self):
        self.process = subprocess.Popen([APP, "--mcp"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.errors = []
        threading.Thread(target=lambda: self.errors.extend(self.process.stderr), daemon=True).start()
        self.next = 0
        began = time.time()
        print("  server:", self.ask("initialize", {"protocolVersion": "2025-06-18"})["serverInfo"], "after %.1f s" % (time.time() - began), flush=True)

    def ask(self, method, params=None):
        self.next += 1
        self.process.stdin.write((json.dumps({"jsonrpc": "2.0", "id": self.next, "method": method, "params": params or {}}) + "\n").encode())
        self.process.stdin.flush()
        while True:
            line = self.process.stdout.readline()
            if not line:
                sys.exit("the app closed the talk:\n" + b"".join(self.errors[-40:]).decode(errors="replace"))
            message = json.loads(line)
            if message.get("id") == self.next:
                if "error" in message:
                    raise RuntimeError(message["error"])
                return message["result"]

    def call(self, tool, /, **arguments):
        began = time.time()
        result = self.ask("tools/call", {"name": tool, "arguments": arguments})
        text = [c["text"] for c in result["content"] if c["type"] == "text"]
        print("  %s %.0f ms: %s%s" % (tool, (time.time() - began) * 1000, "REFUSED " if result["isError"] else "", (text or [""])[0][:220]), flush=True)
        return result

    def data(self, tool, /, **arguments):
        result = self.call(tool, **arguments)
        assert not result["isError"], result
        return json.loads(result["content"][0]["text"])

    def picture(self, to, **arguments):
        result = self.call("render_frame", **arguments)
        for c in result["content"]:
            if c["type"] == "image":
                (SHOTS / to).write_bytes(base64.b64decode(c["data"]))

    def close(self):
        self.process.stdin.close()
        print("  ended with", self.process.wait(120), flush=True)


def switch(on):
    path = DATA / "prefs/settings.properties"
    path.parent.mkdir(parents=True, exist_ok=True)
    kept = [l for l in (path.read_text().splitlines() if path.exists() else []) if not l.startswith("mcpEnabled")]
    path.write_text("\n".join(kept + ["mcpEnabled=" + ("true" if on else "false")]) + "\n")


def shot(name):
    try:
        from PIL import ImageGrab
        ImageGrab.grab().save(SHOTS / name)
    except Exception as e:
        print("  no picture:", e)


SHOTS.mkdir(exist_ok=True)
print("switched off")
switch(False)
c = Client()
assert c.ask("tools/list")["tools"] == []
assert c.call("list_projects")["isError"]
c.close()

print("switched on, the window is closed")
switch(True)
c = Client()
print("  tools:", len(c.ask("tools/list")["tools"]))
p = c.data("create_project", title="Made by an AI app", width=1280, height=720, fps=30, duration=3)["id"]
text = c.data("add_layer", project=p, kind="text", text="Hello from an AI app", font_size=110, end=3000)["layers"][0]
c.data("set_keyframe", project=p, layer=text, property="scale", time=0, value=[0.5, 0.5])
c.data("set_keyframe", project=p, layer=text, property="scale", time=1000, value=[1.1, 1.1], easing="ease_out")
c.data("add_effect", project=p, layer=text, effect="deepglow")
c.data("add_effect", project=p, layer=text, effect="schizomax")
c.picture("mcp-closed.png", project=p, time=1500)
exported = c.data("export_video", project=p, resolution=360, name="mcp-try")["path"]
print("  exported", os.path.getsize(exported), "bytes")

print("a project open in the window")
known = {x["id"] for x in c.data("list_projects")}
window = subprocess.Popen([APP, SCENE])
fresh = set()
for _ in range(40):
    time.sleep(3)
    fresh = {x["id"] for x in c.data("list_projects")} - known
    if fresh and (DATA / "ai.sock").exists():
        break
print("  opened:", fresh, "the window listens:", (DATA / "ai.sock").exists())
time.sleep(15)
if fresh:
    p = fresh.pop()
    before = len(c.data("get_project", project=p)["layers"])
    shot("mcp-open-1.png")
    text = c.data("add_layer", project=p, kind="text", text="LIVE", font_size=300, color="#ff3355")["layers"][0]
    c.data("add_effect", project=p, layer=text, effect="neonaura")
    time.sleep(4)
    shot("mcp-open-2.png")
    c.picture("mcp-open-drawn.png", project=p, time=0)
    c.data("undo", project=p)
    c.data("undo", project=p)
    after = len(c.data("get_project", project=p)["layers"])
    print("  layers before %d, after both steps are taken back %d" % (before, after))
    assert before == after
    print("  copies in the version history:", [f.name for f in DATA.rglob("versions/%s/*.xml" % p)])
    switch(False)
    assert c.call("get_project", project=p)["isError"]
c.close()
window.kill()
print("all as it should be")
