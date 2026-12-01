import os, subprocess, sys, time
ADB = os.environ.get("ADB", "adb"); PKG = "de.opennoodle.gallery.proto"; s = sys.argv[1]; wait = int(sys.argv[2]); dur = sys.argv[3]
def a(*x):
    r = subprocess.run([ADB, "-s", s, *x], capture_output=True, text=True, errors="replace"); return r.stdout + r.stderr
a("shell", "am", "force-stop", PKG); a("logcat", "-c")
a("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity", "--ez", "demo", "true", "--ez", "stress", "true", "--ez", "bench", "true")
time.sleep(wait)
pid = a("shell", "pidof", PKG).strip()
th = a("shell", f"ps -T -p {pid} -o TID,CMD")
tid = [l.split()[0] for l in th.splitlines() if l.strip().endswith("RenderThread")][0]
print(pid, tid)
print(a("shell", f"simpleperf record --app {PKG} -t {tid} -e cpu-clock:u -f 1000 -g --trace-offcpu --duration {dur} -o /data/local/tmp/rt.data")[-600:])
print(a("shell", "simpleperf report -i /data/local/tmp/rt.data --children --sort symbol --percent-limit 2 -n --max-stack 1 2>&1 | head -90")[:9000])
