"""A phone or emulator with the app's control build on it, the files a test makes there, and a test server as another client sees it.

For tools/device-background.py, tools/offline-day.py, tools/overnight.py. Files are only ever made, counted and deleted in FOLDER,
which belongs to these tests; nothing else on the device is touched.
"""

import hashlib
import json
import os
import pathlib
import shlex
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

ADB = os.path.join(os.environ.get("ANDROID_HOME", "/opt/homebrew/share/android-commandlinetools"), "platform-tools", "adb")
ALBUM = "GalleryNativeTest"
FOLDER = f"/storage/emulated/0/Pictures/{ALBUM}"
MEDIA = ["READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_VISUAL_USER_SELECTED", "READ_EXTERNAL_STORAGE", "ACCESS_MEDIA_LOCATION", "POST_NOTIFICATIONS"]


class Failure(Exception):
    pass


class Device:
    def __init__(self, serial, package):
        self.serial, self.package = serial, package

    @property
    def is_emulator(self):
        return self.serial.startswith("emulator-")

    def adb(self, *arguments, check=True, timeout=180):
        done = subprocess.run([ADB, "-s", self.serial, *arguments], capture_output=True, text=True, timeout=timeout)
        if check and done.returncode:
            raise Failure(f"adb {' '.join(arguments)}: {done.stdout}{done.stderr}")
        return done.stdout

    def sh(self, command, check=False, timeout=180):
        return self.adb("shell", command, check=check, timeout=timeout)

    @property
    def sdk(self):
        return int(self.sh("getprop ro.build.version.sdk"))

    def own(self):
        """Only an emulator of one's own may be rebooted, have its settings changed or be emptied."""
        name = self.adb("emu", "avd", "name").split()
        if not self.is_emulator or not name or not name[0].startswith("gna_"):
            raise Failure(f"{self.serial} is {name}: emulators of one's own only")

    # The app

    def install(self, apk):
        out = self.adb("install", "-r", "-t", str(apk), timeout=600)
        if "Success" not in out:
            raise Failure(out)

    def grant(self):
        """The runtime permissions of this package and of no other."""
        for permission in MEDIA:
            self.sh(f"pm grant {self.package} android.permission.{permission} 2>/dev/null")

    def open(self):
        self.sh(f"am start -n {self.package}/de.opennoodle.gallery.app.MainActivity")

    def home(self):
        self.sh("input keyevent KEYCODE_HOME")

    def pid(self):
        return self.sh(f"pidof {self.package}").strip()

    def kill(self):
        """As the system does when it needs memory: jobs and alarms stay."""
        self.sh(f"am kill {self.package}")

    def control(self, what, **extras):
        """See ControlReceiver. Works with the app hidden, and starts its process."""
        flags = ""
        for name, value in extras.items():
            kind = "--ez" if isinstance(value, bool) else "--ei" if isinstance(value, int) else "--es"
            text = str(value).lower() if isinstance(value, bool) else shlex.quote(str(value))
            flags += f" {kind} {name} {text}"
        out = self.sh(f"am broadcast -n {self.package}/de.opennoodle.gallery.app.ControlReceiver --es do {what}{flags}")
        # The rest of the line is the answer, quotes and all.
        at = out.find('data="')
        if at < 0:
            raise Failure(f"no answer to {what}: {out}")
        answer = json.loads(out[at + 6 : out.rindex('"')])
        if "failed" in answer:
            raise Failure(f"{what}: {answer['failed']}")
        return answer

    def report(self):
        return self.control("report")

    def until(self, what, condition, limit=120, every=2.0):
        began = time.time()
        last = None
        while time.time() - began < limit:
            last = condition()
            if last:
                return time.time() - began
            time.sleep(every)
        raise Failure(f"not in {limit} s: {what}")

    # Files of ours

    def scan(self, path):
        self.sh(f"content call --uri content://media --method scan_file --arg {shlex.quote(path)} >/dev/null")

    def place(self, files, folder=FOLDER):
        """files: name -> local path. As another app's: written by the shell, then scanned."""
        self.sh(f"mkdir -p {folder}", check=True)
        for name, path in files.items():
            self.adb("push", str(path), f"{folder}/{name}", timeout=600)
            self.scan(f"{folder}/{name}")

    def clean(self):
        """Deletes the files of these tests, from the media store too. Nothing outside FOLDER."""
        names = [n for n in self.sh(f"ls -A {FOLDER} 2>/dev/null").splitlines() if n]
        for name in names:
            path = f"{FOLDER}/{name}"
            self.sh(f"rm -f {shlex.quote(path)}")
            self.scan(path)
        self.sh(f"rmdir {FOLDER} 2>/dev/null")
        return len(names)


class Server:
    def __init__(self, base):
        self.base, self.token = base, None

    def call(self, method, path, body=None, timeout=60):
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(f"{self.base}/api{path}", data, method=method)
        if data is not None:
            request.add_header("Content-Type", "application/json")
        if self.token:
            request.add_header("Authorization", f"Bearer {self.token}")
        try:
            with urllib.request.urlopen(request, timeout=timeout) as answer:
                text = answer.read()
                return json.loads(text) if text else None
        except urllib.error.HTTPError as e:
            raise Failure(f"{method} {path}: {e.code} {e.read()[:300]}") from e

    def login(self, email, password):
        self.token = None
        self.token = self.call("POST", "/auth/login", {"email": email, "password": password})["accessToken"]
        return self

    def user(self, email, password):
        self.call("POST", "/admin/users", {"email": email, "password": password, "name": "Device", "shouldChangePassword": False})

    def assets(self):
        """All of the user's, trashed ones too: checksum (hex) -> [asset]."""
        found, page = {}, 1
        while page:
            answer = self.call("POST", "/search/metadata", {"page": int(page), "size": 1000, "withDeleted": True, "withExif": False})["assets"]
            for asset in answer["items"]:
                import base64

                found.setdefault(base64.b64decode(asset["checksum"]).hex(), []).append(asset)
            page = answer.get("nextPage")
        return found


def sha1(data):
    return hashlib.sha1(data).hexdigest()


class Factory:
    """Photos and videos that are files of their own: a real picture with its name behind its end."""

    def __init__(self, folder=None):
        self.folder = pathlib.Path(folder or tempfile.mkdtemp(prefix="gallery-device-"))
        self.folder.mkdir(parents=True, exist_ok=True)
        self.bases = {}

    def base(self, kind, size="4000x3000", seconds=8):
        path = self.folder / f"base-{kind}-{size}-{seconds}"
        if not path.exists():
            # Noise, so that it has the size of a photo.
            source = f"nullsrc=s={size}:d={seconds if kind == 'mp4' else 1}:r=30,geq=random(1)*255:128:128" if kind == "jpg" else f"testsrc2=s={size}:d={seconds}:r=30"
            output = ["-frames:v", "1", "-q:v", "6"] if kind == "jpg" else ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-movflags", "+faststart"]
            done = subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", source, *output, f"{path}.{kind}"], capture_output=True, text=True)
            if done.returncode:
                raise Failure(f"ffmpeg: {done.stderr}")
            os.rename(f"{path}.{kind}", path)
        return path

    @staticmethod
    def tail(name):
        return f"\n{name}\n".encode()

    def make(self, name, base):
        path = self.folder / name
        path.write_bytes(base.read_bytes() + self.tail(name))
        return path

    def sha1(self, name, base):
        """Of a file that is made on the device the same way."""
        if base not in self.bases:
            self.bases[base] = base.read_bytes()
        return sha1(self.bases[base] + self.tail(name))
