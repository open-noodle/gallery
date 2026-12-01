import os, subprocess, sys, time, pathlib, threading
ADB = os.environ.get("ADB", "adb"); PKG = "de.opennoodle.gallery.proto"
apk = sys.argv[1]; tag = sys.argv[2]; serials = sys.argv[3:]
D = pathlib.Path(__file__).parent.parent / "bench"; D.mkdir(exist_ok=True)
def run(s):
    def a(*x): return subprocess.run([ADB, "-s", s, *x], capture_output=True, text=True, errors="replace").stdout
    if apk != "-":
        o = a("install", "-r", apk); assert "Success" in o, (s, o)
        a("shell", "cmd", "package", "compile", "-m", "speed", "-f", PKG)
    a("shell", "am", "force-stop", PKG); a("logcat", "-c")
    a("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity", "--ez", "demo", "true", "--ez", "stress", "true", "--ez", "bench", "true")
    mem = []
    for k in range(55):
        time.sleep(5)
        m = a("shell", "dumpsys", "meminfo", PKG)
        t = [l for l in m.splitlines() if "TOTAL PSS" in l]; b = [l for l in m.splitlines() if "nonmalloced" in l and "Bitmap" in l]
        if t: mem.append((int(t[0].split()[2]) // 1024, int(b[0].split()[2]) if b else 0))
        o = a("logcat", "-d", "-v", "brief", "-s", "bench:*", "AndroidRuntime:E")
        if ": done" in o or "FATAL" in o: break
    o = a("logcat", "-d", "-v", "time", "-s", "bench:*", "AndroidRuntime:E")
    o += f"\nPSS peak MB {max([m[0] for m in mem] or [0])}  hw bitmaps peak {max([m[1] for m in mem] or [0])}\n"
    (D / f"{tag}-{s}.txt").write_text(o)
ts = [threading.Thread(target=run, args=(s,)) for s in serials]
[t.start() for t in ts]; [t.join() for t in ts]
for s in serials:
    print("=====", s); t = (D / f"{tag}-{s}.txt").read_text().splitlines()
    for l in t:
        if "STALL" not in l: print(l.split("): ", 1)[-1])
    print("stall samples", sum("STALL" in l for l in t))
