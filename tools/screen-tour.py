"""
A tour of Libri's screens on a running emulator or phone, by what its accessibility tree shows: on each screen every
part the tour expects is there, every key stands inside the screen, no two keys overlap, and each is large enough to
touch. Python's standard library and adb only.

    python tools/screen-tour.py [--package io.github.sadsnake1.libri.debug] [--shots DIR] [--eink] [--book NAME]

Start it with the app installed and a library in it. Exits 1 when a check fails, and says which screen and part.
`--eink` turns Settings › General › E-ink on first and off again at the end (a debug build: the switch's state is read
from the app's own settings through run-as). Last, a book is opened (the first on the Read shelf, or the one whose
name begins with `--book`), the app left for the home screen and brought back: its page must draw as it did (a page
whose picture was let go while the app was hidden came back without it, 19 December).

With several emulators running, adb's own ANDROID_SERIAL names the one toured: an Android 13 image without Google's
Play system updates is the nearest thing to an e-reader (Libri 102's review, item 33), run beside the usual image and
the pictures and paint counts compared.
"""
import argparse
import json
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
import zlib

# The smallest key to touch, in dp (Tokens.TOUCH is 44; 40 leaves room for rounding at odd densities).
LEAST_TOUCH_DP = 40
# A part's view reaches past its shape for its shadow's room, so two parts side by side or one under another meet in a
# strip that thin by design: an overlap counts only when it is thicker than two such rooms, in dp.
SHADOW_ROOMS_DP = 24


def adb_path():
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if home:
        for name in ("adb.exe", "adb"):
            p = os.path.join(home, "platform-tools", name)
            if os.path.isfile(p):
                return p
    found = shutil.which("adb")
    if not found:
        sys.exit("adb not found: set ANDROID_HOME or put adb on the PATH")
    return found


ADB = adb_path()


def adb(*args):
    return subprocess.run([ADB, *args], capture_output=True).stdout.decode("utf-8", "replace")


class Node:
    def __init__(self, label, bounds, clickable, cut=False):
        self.label = label
        self.left, self.top, self.right, self.bottom = bounds
        self.clickable = clickable
        # Cut off by the edge of the list it scrolls in: only part of it shows, so its size says nothing.
        self.cut = cut

    def area(self):
        return max(0, self.right - self.left) * max(0, self.bottom - self.top)

    def overlap(self, other):
        """How thick the strip the two share is, in px (its narrower side), 0 when they do not meet."""
        w = min(self.right, other.right) - max(self.left, other.left)
        h = min(self.bottom, other.bottom) - max(self.top, other.top)
        return min(w, h) if w > 0 and h > 0 else 0

    def contains(self, other):
        return self.left <= other.left and self.top <= other.top and self.right >= other.right and self.bottom >= other.bottom

    def __repr__(self):
        return f'"{self.label}" [{self.left},{self.top}][{self.right},{self.bottom}]'


BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


def screen_nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/tour.xml")
    xml = adb("exec-out", "cat", "/sdcard/tour.xml")
    start = xml.find("<?xml")
    if start < 0:
        return []
    root = ET.fromstring(xml[start:].strip())
    out = []

    def walk(n, frame):
        m = BOUNDS.match(n.get("bounds", ""))
        box = tuple(int(v) for v in m.groups()) if m else None
        if box and n.get("scrollable") == "true":
            frame = box
        if box and n.tag == "node":
            label = n.get("text") or n.get("content-desc") or ""
            cut = frame is not None and (box[1] <= frame[1] or box[3] >= frame[3])
            out.append(Node(label, box, n.get("clickable") == "true", cut))
        for child in n:
            walk(child, frame)

    walk(root, None)
    return out


def screen_size():
    # The override when there is one: it is listed last.
    w, h = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1]
    return int(w), int(h)


def density():
    out = adb("shell", "wm", "density")
    values = re.findall(r"(\d+)", out)
    return int(values[-1]) / 160.0


def find(nodes, label):
    q = label.lower()
    exact = [n for n in nodes if n.label.lower() == q]
    if exact:
        return exact[0]
    near = [n for n in nodes if q in n.label.lower()]
    return near[0] if near else None


def tap(label, wait=2.0):
    for _ in range(3):
        n = find(screen_nodes(), label)
        if n:
            adb("shell", "input", "tap", str((n.left + n.right) // 2), str((n.top + n.bottom) // 2))
            time.sleep(wait)
            return True
        time.sleep(1.0)
    return False


def back(wait=1.5):
    adb("shell", "input", "keyevent", "4")
    time.sleep(wait)


def check(name, expect, width, height, d, problems, paged=False):
    nodes = screen_nodes()
    for label in expect:
        # With E-ink on a list turns by the page: a part not on this page is looked for on the next ones.
        turned = 0
        while paged and not find(nodes, label) and turned < 3:
            adb("shell", "input", "keyevent", "93")
            time.sleep(1.5)
            nodes = screen_nodes()
            turned += 1
        if not find(nodes, label):
            problems.append(f"{name}: no part says \"{label}\"")
    keys = [n for n in nodes if n.clickable and n.area() > 0 and n.label]
    for k in keys:
        if k.left < 0 or k.top < 0 or k.right > width or k.bottom > height:
            problems.append(f"{name}: {k} runs past the screen")
        if not k.cut and min(k.right - k.left, k.bottom - k.top) < LEAST_TOUCH_DP * d - 1:
            problems.append(f"{name}: {k} is smaller than {LEAST_TOUCH_DP} dp to touch")
    for i, a in enumerate(keys):
        for b in keys[i + 1:]:
            if a.contains(b) or b.contains(a):
                continue
            if a.overlap(b) > SHADOW_ROOMS_DP * d:
                problems.append(f"{name}: {a} and {b} overlap")
    return nodes


def png_rows(data):
    """A PNG's size and its rows as stored (each with its filter byte): equal pictures from one encoder store equal rows."""
    pos, width, height, packed = 8, 0, 0, b""
    while pos < len(data):
        length = int.from_bytes(data[pos:pos + 4], "big")
        kind = data[pos + 4:pos + 8]
        body = data[pos + 8:pos + 8 + length]
        if kind == b"IHDR":
            width, height = int.from_bytes(body[0:4], "big"), int.from_bytes(body[4:8], "big")
            per = {6: 4, 2: 3, 0: 1, 4: 2}.get(body[9], 4)
        elif kind == b"IDAT":
            packed += body
        pos += 12 + length
    raw = zlib.decompress(packed)
    stride = 1 + width * per
    return width, height, [raw[i * stride:(i + 1) * stride] for i in range(height)]


def leave_and_return(name, prefix, problems, shots):
    """Opens a book, leaves for the home screen and comes back: the page, between its head and its foot, must not change."""
    to_shelf()
    tap("Read")
    for _ in range(12):
        adb("shell", "input", "keyevent", "92")
    time.sleep(1)
    nodes = screen_nodes()
    covers = [n for n in nodes if n.clickable and n.label and n.top > 0 and (not prefix or n.label.lower().startswith(prefix.lower()))
              and not find([n], "Search") and n.label not in ("Read", "Listen", "Stats")]
    book = next((n for n in covers if n.bottom - n.top > n.right - n.left), None)
    if book is None:
        problems.append(f"{name}: no book to open" + (f" whose name begins \"{prefix}\"" if prefix else ""))
        return
    adb("shell", "input", "tap", str((book.left + book.right) // 2), str((book.top + book.bottom) // 2))
    time.sleep(6)
    shot = lambda: subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True).stdout
    before = shot()
    adb("shell", "input", "keyevent", "3")
    time.sleep(3)
    adb("shell", "monkey", "-p", PACKAGE[0], "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(4)
    after = shot()
    if shots:
        for tag, data in (("before", before), ("after", after)):
            with open(os.path.join(shots, f"leave-and-return-{tag}.png"), "wb") as f:
                f.write(data)
    w0, h0, rows0 = png_rows(before)
    w1, h1, rows1 = png_rows(after)
    if (w0, h0) != (w1, h1):
        problems.append(f"{name}: the screen came back {w1} x {h1}, not {w0} x {h0}")
    else:
        # Between the page's head (its clock) and its foot (the page number): an eighth of the screen off each end.
        top, bottom = h0 // 8, h0 - h0 // 8
        changed = sum(1 for y in range(top, bottom) if rows0[y] != rows1[y])
        if changed > (bottom - top) // 50:
            problems.append(f"{name}: the page drew differently after the app came back ({changed} of {bottom - top} rows changed)")
    back()


def eink_on(package):
    """Whether E-ink is on: the switch says nothing to UI Automator, so the debug build's settings are read."""
    folder = tempfile.mkdtemp()
    try:
        for name in ("libri.db", "libri.db-wal", "libri.db-shm"):
            data = subprocess.run([ADB, "exec-out", "run-as", package, "cat", "databases/" + name], capture_output=True).stdout
            if data and not data.startswith(b"run-as:"):
                with open(os.path.join(folder, name), "wb") as f:
                    f.write(data)
        if not os.path.isfile(os.path.join(folder, "libri.db")):
            sys.exit("cannot read the app's settings: --eink needs a debug build")
        con = sqlite3.connect(os.path.join(folder, "libri.db"))
        row = con.execute("select value from settings where key = 'reader'").fetchone()
        con.close()
        return bool(row and json.loads(row[0]).get("stillScreen"))
    finally:
        shutil.rmtree(folder, ignore_errors=True)


def to_shelf():
    for _ in range(5):
        if find(screen_nodes(), "Search"):
            return
        back()


def set_eink(package, on):
    """Settings › General › E-ink to `on`; false when it would not."""
    if eink_on(package) == on:
        return True
    to_shelf()
    tap("Read")
    tap("Settings")
    tap("General")
    tap("E-ink")
    time.sleep(1.5)
    to_shelf()
    return eink_on(package) == on


# The package toured, for bringing the app back after the home screen.
PACKAGE = ["io.github.sadsnake1.libri.debug"]

TOUR = [
    # (screen, how to get there, what it shows)
    ("Read shelf", [("tap", "Read")], ["Search", "Read", "Listen", "Stats"]),
    ("Listen shelf", [("tap", "Listen")], ["Search", "Read", "Listen", "Stats"]),
    ("Stats", [("tap", "Stats")], ["Reviews", "Insights", "Library", "See all", "See more", "See data"]),
    ("Insights", [("tap", "See more")], ["Insights", "Change the period"]),
    ("Library page", [("back", ""), ("tap", "See data")], ["Library", "On your shelves", "Formats"]),
    ("Reviews", [("back", ""), ("tap", "See all")], ["Reviews"]),
    ("Settings", [("back", ""), ("tap", "Read"), ("tap", "Settings")], ["Settings"]),
    # The four pages of one list (docs/reviews/2026-12-18/one-list), each from Settings and back to it.
    ("Folders", [("tap", "Folders")], ["Folders", "Add a folder", "Show on the shelf"]),
    ("Fonts", [("back", ""), ("tap", "Fonts")], ["Fonts", "Your fonts folder", "With Libri"]),
    ("Dictionary", [("back", ""), ("tap", "Dictionary")], ["Dictionary", "Look up a word you select", "Languages you read"]),
    ("Translation", [("back", ""), ("tap", "Translation")], ["Translation", "Translate to"]),
]


def main():
    ap = argparse.ArgumentParser(description=__doc__.strip().split("\n")[0])
    ap.add_argument("--package", default="io.github.sadsnake1.libri.debug")
    ap.add_argument("--shots", default="", help="a folder for a screenshot of each screen")
    ap.add_argument("--eink", action="store_true", help="with Settings › General › E-ink on (off again at the end)")
    ap.add_argument("--book", default="", help="the start of a book's name on the Read shelf for the leave-and-return step")
    args = ap.parse_args()
    PACKAGE[0] = args.package
    if args.shots:
        os.makedirs(args.shots, exist_ok=True)
    adb("shell", "am", "start", "-n", f"{args.package}/libri.app.shell.MainActivity")
    time.sleep(6)
    # Back to the shelf, whatever was open.
    for _ in range(4):
        if find(screen_nodes(), "Search"):
            break
        back()
    width, height = screen_size()
    d = density()
    problems = []
    if args.eink and not set_eink(args.package, True):
        sys.exit("E-ink would not turn on")
    for name, steps, expect in TOUR:
        for what, label in steps:
            if what == "back":
                back()
            elif not tap(label):
                problems.append(f"{name}: nothing to tap says \"{label}\"")
        check(name, expect, width, height, d, problems, paged=args.eink)
        if args.shots:
            path = os.path.join(args.shots, re.sub(r"[^a-z0-9]+", "-", name.lower()) + ".png")
            with open(path, "wb") as f:
                f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True).stdout)
        print(("ok   " if not any(p.startswith(name + ":") for p in problems) else "FAIL ") + name)
    back()
    leave_and_return("Leave and return", args.book, problems, args.shots)
    print(("ok   " if not any(p.startswith("Leave and return:") for p in problems) else "FAIL ") + "Leave and return")
    if args.eink and not set_eink(args.package, False):
        problems.append("E-ink would not turn off again")
    for p in problems:
        print("  " + p)
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
