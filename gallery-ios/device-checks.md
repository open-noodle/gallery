# Device checks

What only a real device can show (spec 8). A row nobody ran says so. Simulator and Mac results are not entered here.

| Slice | Check | Device | Who, when | Result |
| --- | --- | --- | --- | --- |
| 9a | Upload extension: built-in address, body, headers, results, new photo after swiping the app away | iPad Air M4, iOS 27.2.1 | Session with owner, 2026-12-01 | Works, development build; `specs/research/2026-12-01-native-ios-background-spike.md` |
| 9a | The same without test mode, iCloud Photos on | iPad Air M4 | Same | Works, 25 to 30 s |
| 9a | The same from a TestFlight build; over hours on battery; taken while locked for long; photos only in iCloud; cellular; iPhone | | Not run | |
| 9a | Continued task, background session after a kill | iPad Air M4 | Same | Works |
| 9a | Continued task locked, in low power, cancelled by the user; session after swiping the app away; refresh and processing tasks | | Not run | |
| 9c | The extension with upload keys on and a server with `rawUpload`: jobs made from the rules, video then photo of a Live Photo, outcomes taken in before sync, a refusal retried once, cancel when the app sends the version, Wi-Fi-only option, iCloud-only photo sent unhashed then fetched for the hasher, sign-out cancels | | Not run (upload keys are off) | |
| 3 | Grid benchmark, 200,000 photos (prototype) | iPad Air M4 | Session, 2026-12-01 | 60 fps, no gap over 16.7 ms |
| 3 | The same at 120 Hz; the app instead of the prototype; hitches with `xctrace` | | Not run | |
| 5 | Local network prompt, denial and recovery | | Not run | |
| 5 | Network fingerprint on Wi-Fi, VPN, cellular, hotspot | | Not run | |
| 5 | Start before the first unlock after a reboot | | Not run | |
| 5 | Certificate import, OAuth, share sheet of the log | | Not run | |
| 5 | Keychain after uninstall and reinstall; restore from a backup | | Not run | |
| 6 | Memory of a first sync of a large library, in front and in background | | Not run | |
| 6 | Database: full build and patch, commit time with `fullfsync`, locked device, energy | | Not run | |
| 7 | Same-second edit, revert, favorite as PhotoKit reports them | | Not run (simulator only) | |
| 7 | First index of a large library; hashing speed and energy; iCloud download, progress, free space; shared albums; bursts; RAW; edited Live Photo | | Not run | |
| 7 | Limited access and its picker; VoiceOver | | Not run | |
| 7 | Comparison with the Flutter app's hashes and choices | | Not run, needs one small Flutter change | |
| 15 | Feel of opening, closing, catching, zoom | | Not run | |
| 15 | HDR, Live Photos from the library and the server, haptics, audio session and silent switch, 120 Hz | | Not run | |
| 15 | VoiceOver, Voice Control, hardware keyboard, pointer, Stage Manager; `ViewerMedia` (never run) and the video loader on a device | | Not run | |
