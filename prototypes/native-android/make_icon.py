"""Turns branding/assets/logo-mark.svg into the launcher drawable. Run from the repo root."""
import pathlib
import re

svg = pathlib.Path("branding/assets/logo-mark.svg").read_text()
paths = re.findall(r'<path d="([^"]+)" fill="([^"]+)"', svg)
body = "".join(f'  <path android:fillColor="{c}" android:pathData="{d}" />\n' for d, c in paths)
out = pathlib.Path("prototypes/native-android/app/src/main/res/drawable/icon.xml")
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(
    '<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="48dp" android:height="48dp" '
    f'android:viewportWidth="35" android:viewportHeight="35">\n{body}</vector>\n'
)
