"""
How many frames Libri draws for one action, on a running emulator or phone: Android's own count
(`dumpsys gfxinfo <package>`), reset, the action done with the screen tour's helpers, then read two seconds later. No
code in the app. Python's standard library and adb only.

    python tools/paint-count.py ACTION [--book "title as the shelf says it"] [--package ...]

ACTION is one of: idle (five seconds on the shelf: must be 0, or no count means anything), settings-row (a tap on a
row of Settings), contents (opening the Contents sheet of an open book), shelf-key (one page key on the shelf),
page-turn (one page key in an open book), contents-swipe (one swipe up in Contents), cold-shelf (the app started
from nothing to its shelf: every frame since the process began), idle-book (sixty seconds in an open book, hands off).
The book is the first on the Read shelf whose words begin with --book. With several emulators running, adb's own
ANDROID_SERIAL names the one counted (an Android 13 image without Play system updates, as the screen tour says).
"""
import argparse
import importlib.util
import os
import re
import sys
import time

_spec = importlib.util.spec_from_file_location("screen_tour", os.path.join(os.path.dirname(os.path.abspath(__file__)), "screen-tour.py"))
tour = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tour)

ACTIONS = ["idle", "settings-row", "contents", "shelf-key", "page-turn", "contents-swipe", "cold-shelf", "idle-book"]


def frames(package):
    m = re.search(r"Total frames rendered:\s*(\d+)", tour.adb("shell", "dumpsys", "gfxinfo", package))
    return int(m.group(1)) if m else -1


def reset(package):
    tour.adb("shell", "dumpsys", "gfxinfo", package, "reset")


def key(code):
    tour.adb("shell", "input", "keyevent", str(code))


def open_book(prefix):
    tour.to_shelf()
    tour.tap("Read")
    # A shelf that turns by the page (E-ink) may stand on a later page: back to the first.
    for _ in range(12):
        key(92)
    time.sleep(1)
    nodes = tour.screen_nodes()
    book = next((n for n in nodes if n.label.lower().startswith(prefix.lower())), None)
    if book is None:
        sys.exit(f"no book on the Read shelf begins with \"{prefix}\"")
    tour.adb("shell", "input", "tap", str((book.left + book.right) // 2), str((book.top + book.bottom) // 2))
    time.sleep(6)


def bars_up():
    if not tour.find(tour.screen_nodes(), "Contents"):
        w, h = tour.screen_size()
        tour.adb("shell", "input", "tap", str(w // 2), str(h // 2))
        time.sleep(1.5)


def main():
    ap = argparse.ArgumentParser(description=__doc__.strip().split("\n")[0])
    ap.add_argument("action", choices=ACTIONS)
    ap.add_argument("--package", default="io.github.sadsnake1.libri.debug")
    ap.add_argument("--book", default="", help="the start of a book's name on the Read shelf (contents, page-turn, contents-swipe, idle-book)")
    args = ap.parse_args()
    pkg = args.package
    if args.action in ("contents", "page-turn", "contents-swipe", "idle-book") and not args.book:
        sys.exit("--book is needed for " + args.action)
    if args.action == "cold-shelf":
        tour.adb("shell", "am", "force-stop", pkg)
        time.sleep(1)
        tour.adb("shell", "am", "start", "-n", f"{pkg}/libri.app.shell.MainActivity")
        time.sleep(10)
        print(f"{args.action}: {frames(pkg)} frames")
        return
    tour.adb("shell", "am", "start", "-n", f"{pkg}/libri.app.shell.MainActivity")
    time.sleep(3)
    tour.to_shelf()
    wait = 2.0
    if args.action == "idle":
        tour.tap("Read")
        wait = 5.0
        act = lambda: None
    elif args.action == "settings-row":
        tour.tap("Read")
        tour.tap("Settings")
        act = lambda: tour.tap("Fonts", wait=0)
    elif args.action == "shelf-key":
        tour.tap("Read")
        act = lambda: key(93)
    else:
        open_book(args.book)
        if args.action == "page-turn":
            act = lambda: key(93)
        elif args.action == "idle-book":
            wait = 60.0
            act = lambda: None
        else:
            bars_up()
            if args.action == "contents":
                act = lambda: tour.tap("Contents", wait=0)
            else:
                tour.tap("Contents")
                w, h = tour.screen_size()
                act = lambda: tour.adb("shell", "input", "swipe", str(w // 2), str(h * 3 // 4), str(w // 2), str(h // 3), "250")
    time.sleep(2)
    reset(pkg)
    act()
    time.sleep(wait)
    print(f"{args.action}: {frames(pkg)} frames")
    tour.to_shelf()


if __name__ == "__main__":
    main()
