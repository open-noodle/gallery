import os, subprocess, sys, time, pathlib
ADB = os.environ.get("ADB", "adb"); PKG = "de.opennoodle.gallery.proto"
S = pathlib.Path(__file__).parent.parent; O = S / "look"; O.mkdir(exist_ok=True)
apk, s = sys.argv[1], sys.argv[2]
def a(*x): return subprocess.run([ADB, "-s", s, *x], capture_output=True, text=True, errors="replace").stdout
print(a("install", "-r", apk)[-20:]); a("shell", "cmd", "package", "compile", "-m", "speed", "-f", PKG)
a("shell", "am", "force-stop", PKG); a("logcat", "-c")
a("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity", "--ez", "demo", "true", "--ez", "stress", "true", "--ez", "bench", "true")
for k in range(200):
    if "scrub shake" in a("logcat", "-d", "-s", "bench:*"): break
    time.sleep(.4)
a("shell", "screenrecord", "--time-limit", "8", "--bit-rate", "20000000", "/data/local/tmp/l.mp4")
a("pull", "/data/local/tmp/l.mp4", str(O / "l.mp4"))
time.sleep(1); (O / "end.png").write_bytes(subprocess.run([ADB, "-s", s, "exec-out", "screencap", "-p"], capture_output=True).stdout)
# fine steps after the hold changes at t=2..4
subprocess.run(["ffmpeg", "-v", "error", "-y", "-ss", "2.2", "-i", str(O / "l.mp4"), "-vf", "fps=7,scale=520:-1,tile=5x2", "-frames:v", "1", str(O / "seq.png")])
