# Native Android: what background backup may do (spike 8a)

Measurements for `specs/2026-12-01-native-android-app-design.md` 4.5, 4.6, 4.8 and finding 8, taken on 2026-12-01 before the upload engine is built. Throwaway code: `prototypes/native-android-backup-spike/`. Raw logs: its `bench/raw/` (file names below are relative to that folder).

**How to read a claim.** **[M]** measured here, with the log. **[C]** read from the device's own JobScheduler configuration, not timed. **[I]** inferred from documentation or from neighbouring measurements. **[U]** untested.

| Name | Device | Notes |
| --- | --- | --- |
| S14 | Samsung SM-A526U1, Android 14, One UI | Physical, on charger, 2025-03 patch. Logs `samsung-a14-session*.jsonl` |
| X16 | Xiaomi 25099RP13G, Android 16, HyperOS | Physical. **The install was refused** (`INSTALL_FAILED_USER_RESTRICTED`, a confirmation on the tablet). Only its configuration was read. **Results pending**: the owner was using the tablet, so it was left alone |
| E11, E14, E16 | Google APIs emulators, API 30, 34, 36 | `a11-emu-*`, `a14-emu-*`, `a16-emu-*`. AOSP behaviour, few apps, loaded Mac: latencies are upper bounds |

JobScheduler limits on S14 and X16 are identical to the emulator of the same version (`jobscheduler-constants-*.txt`, [C]), so neither vendor changes the quota numbers. What One UI and HyperOS add on top (sleeping apps, autostart) is [U].

## 1. User-initiated transfer job (API 34+)

- **Scheduling needs** `RUN_USER_INITIATED_JOBS` (else `SecurityException`), a network constraint (else `IllegalArgumentException`), no delay, no period. A charging constraint is accepted. [M, S14, E16]
- **It can be scheduled in `onStop`.** The spec expected no. It worked 0, 2 and 4 s after `onStop` and failed at 6 s and later, on S14 and E16. [M] The failure is `RESULT_FAILURE`, **not an exception**; `canRunUserInitiatedJobs()` stays true. From a receiver, a regular job or a running transfer job in the background it fails the same way. [M] We still schedule it while visible: the 4 to 6 s window is not documented.
- **It keeps running** after home, swipe from recents, screen off, forced Doze, battery saver, data saver (Wi-Fi) and standby bucket `restricted`. [M, E16; home and swipe also S14] After a swipe the process is killed only when the job ends. The longest run was 10 min on S14 (ended by us; 539 uploads, largest gap 4.7 s) and 47 min on E16 on battery with the screen off (2,786 uploads, no gap over 5 s, ended by us). The limit is 6 h guaranteed, 12 h per run, 24 h cumulative. [C, read on the running job]
- **Process killed:** the system restarted it and the job 2.6 s later. [M, E16] The journal must therefore be right after any kill.
- **Network lost or no longer matching:** stopped with `CONSTRAINT_CONNECTIVITY`; restarted by the system, still user-initiated, about 7 s after Wi-Fi and data were switched on, with the app in the background. An unmetered job stopped when Wi-Fi became metered and resumed when it was unmetered again. [M, E16]
- **A notification is mandatory.** Without `setNotification` the process was killed 10.1 s after start ("required notification not provided"). With notification permission denied the job runs and shows nothing. [M, E16]
- **What ends it:** our cancel; `BACKGROUND_RESTRICTION` at once when the user restricts the app; force stop; and **Stop in the Task Manager**, which kills the process and drops the job with **no `onStopJob` call**. A stop for timeout is retried after backoff, still user-initiated. [M, E16]

## 2. Foreground service and job quotas

`dataSync` service:

| | E11 | E14 | E16 |
| --- | --- | --- | --- |
| Started while visible, then home and swipe | Runs | Runs | Runs |
| Started in `onStop` | Allowed | Allowed | **Refused** |
| Started from a receiver or a job in the background | Allowed | `ForegroundServiceStartNotAllowedException` | Same |
| `setForeground` from a WorkManager worker in the background | Allowed | Refused | Refused |
| Time limit | None | None | 6 h a day [C]. Shortened to 90 s: `onTimeout`, then a crash 10 s later if ignored. Opening the app allowed a new start at once |

All [M] except where marked (`fgs-*.console.txt`).

Regular jobs, on battery:

| Bucket | Android 11 and 14 [C] | Android 16 [C] | Measured |
| --- | --- | --- | --- |
| Active | 10 min per rolling 10 min | 20 min per 60 min | E14, started visible, left after 1 min: 30 min, then `TIMEOUT`. E16, same: **`QUOTA` exactly 20 min after leaving**, resumed 41 min later, another 20 min, then one extra 10 min run |
| Working set | 10 min per 2 h, 10 sessions | 10 min per 4 h, 10 sessions | E16: stopped at 10 min 0 s (`TIMEOUT`), then out of quota |
| Frequent | 10 min per 8 h, 8 sessions | 10 min per 12 h | Duration [U] |
| Rare | 10 min per 24 h, 3 sessions | Same | E16: see batching |
| Restricted | 10 min per 24 h, 1 session | Same | E16: ran once, 10 min (`TIMEOUT`), 29 min after it was ready, at the moment another of our test packages was started |
| Any, charging | No quota | No quota | E16: 30 min 0 s, `TIMEOUT`, started again 6 min later |

Two more rules matter more than the minutes:

- **Batching.** Outside the active bucket a ready job with quota still waits until 5 such jobs are ready device-wide, or 31 min have passed *and* something makes JobScheduler look again. On E16 a ready rare-bucket job with full quota had not started after 126 min; the system's own dump says "Ready: true" (`dumpsys-a16-rare-ready-but-batched.txt`). [M] A phone with hundreds of jobs reaches the 5 sooner, but S14 still showed it, on charger (section 4).
- **Sessions.** Every separate run costs one session: 3 a day in rare, 10 per window in working set. [C] Many small runs waste quota.

`JobParameters.getStopReason()` is missing on Android 11 (API 31+). [M]

## 3. Resume latency after leaving the app

Uploading in process, then home. Gap measured at the server (`tools/successor_report.py`).

| What is enqueued | S14 | E16 |
| --- | --- | --- |
| Nothing (control) | Continues, no gap, 75 s observed | **Network cut 4.3 s after leaving**: connects time out, process alive |
| Regular job with network, when uploading starts | Runs at once while visible, no gap (max 1.5 s) | Same (max 1.0 s) |
| Regular job in `onStop` | Starts in 0.0 s, no gap | 0.1 s, no gap |
| Expedited job in `onStop` | 0.0 s | 0.0 s |
| User-initiated job in `onStop` | 0.0 s | 0.0 s |
| Regular job with 10 s delay | Started 17.5 s after scheduling | 10.0 s (uploads not measured: harness error) |
| WorkManager, when uploading starts | 0 s, no gap | [U] |

All [M]. So the successor is a **job that already runs while the app is visible** and holds the one uploader, not a job waiting to take over. On Android 16 it is also what keeps network access: after the job ended in S6 the uploads went on for 5 s and then failed.

## 4. Content-triggered job

Photos written by another uid and scanned; times are from the file write to `onStartJob`, active bucket.

- Latency: 10.6 to 12.0 s with default delays (E11, E16); 0.6 to 2.0 s with update delay 0.5 to 1 s (E11, E16; S14 2.0 s). WorkManager 1.5 to 2.0 s on E11. [M]
- **Coalescing** works: update delay 15 s, max 40 s, a photo every 5 s: one run 40.0 s after the first with 8 or 9 URIs, and one 15 s after the last. [M, E11, E16]
- **Re-arm at the end of the job** loses nothing: photos taken during a 30 s run were delivered in one follow-up run within 40 ms of the first finishing. URIs may repeat. [M, E11, E16, S14]
- **Re-arm at the start** (same id) stops the running job within 10 ms. Two alternating ids do the same to each other. [M] Re-arming before `jobFinished` also produces an extra `onStopJob(CANCELLED_BY_APP)` that must not be stored as a real stop. [M]
- A pending row (a camera that inserts first) triggers once on insert and once on publish. [M]
- Process killed: job unaffected [I, from 1]. **Task Manager Stop: the content, periodic and delayed jobs survive**, and a photo taken afterwards started the content job. [M, E16] **Force stop: all jobs gone.** On E16 the next launch delivers `BOOT_COMPLETED` to the app, a free "you were force-stopped" signal. [M] **Reboot: the content job is gone, a persisted periodic job survives.** [M, E11, E16]
- **Outside the active bucket it is batched like any job**: working set ran for two photos and then not for the next 12 (3.5 min); frequent (E14) ran once, then not for 9 min, both with quota left and "Ready: true". [M] **S14, on charger, 462 registered jobs**: working set first photo 1.4 s, second 28.6 s (released together with another job); rare first 1.4 s, the next two still "Ready: true" and not run after 3 min. [M, `samsung-a14-session3.jsonl`] The first run is immediate because the job was armed while the app was visible; a job re-armed in the background is batched [I]. Rare (E16) ran once and then went out of quota, because the app had used its 10 min earlier that day: **one long upload run also spends the new-photo trigger's quota**. [M] On E16 the dump shows a "media backup exemption" that JobScheduler grants only to the user's cloud media provider, Google Photos on both physical devices. [C; not obtainable for us, I]
- Picking another photo under partial access triggers nothing. [M, E16, `a16-emu-noperm-partial-access.jsonl`]

## 5. Network constraint without validated internet

Wi-Fi with validation blocked, server reachable (`NV*` in the E11, E14, E16 logs):

| Constraint | Starts? |
| --- | --- |
| `NETWORK_TYPE_ANY`, `UNMETERED`, user-initiated with either | **No.** Pending reason: connectivity |
| `setRequiredNetwork(NetworkRequest)` with `INTERNET` only, no `VALIDATED` | **Yes**, also in the background 4 to 5 s after Wi-Fi returns, persisted, and user-initiated (E14, E16) |
| The same with only `NOT_METERED` | **Yes** on an unmetered network; stays pending on metered Wi-Fi or cellular |
| WorkManager `CONNECTED` | Did not start (E16) |

All [M] on E11, E14, E16. The network had `INTERNET`, `NOT_METERED`, `NOT_VPN`, not `VALIDATED`. `NETWORK_TYPE_*` adds `VALIDATED` silently. WorkManager 2.11 offers `setRequiredNetworkRequest`: [U]. VPN: no VPN was active on any device; capability behaviour [U]. A captive portal network would also match, so the server check stays.

## 6. Early 200 with `x-immich-checksum`

OkHttp 5.3.2, 40 MB body, server answers duplicate from the headers, as `AssetUploadInterceptor` does. S14 over Wi-Fi and E16 agree ([M], `early` events, `nginx-access.log`):

| Server | Bytes sent by the client |
| --- | --- |
| Node HTTP/1.1, keep-alive (**Gallery today**, direct) | **All 40 MB**: OkHttp writes the body before reading the answer, Node reads and drops it |
| Node, `Connection: close` on the early answer | 0.4 to 1 MB. OkHttp hit a broken pipe and **still returned the 200**, 5 of 5 on S14 |
| Reset after answering, response already received | 1 to 1.6 MB, 200 returned, 5 of 5 |
| `Expect: 100-continue`, Node default | All: Node sends 100 by itself |
| `Expect: 100-continue`, server answers it finally (`checkContinue`) | **0 bytes** |
| nginx buffering requests (E16 only) | All. With `Connection: close` from Node behind it: **502 after 3 to 10 s** |
| nginx `proxy_request_buffering off`, HTTP/1.1 | All |
| The same, HTTP/2 (normal or duplex) | 64 to 96 KB |
| Node HTTP/2, reset with `NO_ERROR` | 64 KB |
| Node HTTP/2 that keeps reading, normal / duplex request | All (10.3 s on S14 against 2.7 s over HTTP/1.1: Node's default flow-control window) / 64 KB |

**Nothing in the client saves the bytes over plain HTTP/1.1, and the server-side fix breaks the most common proxy.** The check call before the upload is the saving; the header is only protection.

## 7. MediaStore

| Action (owned photo, E11, E14, E16 unless noted) | Result [M] |
| --- | --- |
| Favorite, rename, move | Same id, `GENERATION_MODIFIED` moves, size and date do not |
| `mv` by another app (E11, E14) | Same id; generation moves at once, no scan needed |
| Edit in place, different second | Generation and date move |
| **Edit in place in the same second, same size** | **Nothing on the row moves**: not generation, not date, not size, not after 2.5 s. Only the volume generation does |
| Edit by file path in our own process, with or without restoring the modified time | Row unchanged until a scan |
| Trash, untrash | Row disappears from normal queries, returns with a new generation |
| Reset of the media provider's data (E11, E14) | `getVersion` changes, **ids change and generations restart below the stored value** |
| Photo newly picked under partial access (E16, twice) | Appears with its **old** generation (79, then 65) when the volume was already at 90 and 93 |

- `getVersion` is a short opaque string on 16 and a longer one on 11 and 14: compare for equality only. [M]
- `setRequireOriginal` with `ACCESS_MEDIA_LOCATION`: bytes equal the file (JPEG, HEIC, MP4). Without it: `UnsupportedOperationException`. A plain open without it returns the **same size and different bytes** for a photo with GPS, and identical bytes for one without. Revoking the permission kills the process. [M, E11, E16]
- `EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT` is accepted together with `setRequireOriginal` and changes nothing on emulators, where nothing is transcoded. S14 and X16 have `sys.fuse.transcode_enabled=true`; a real transcoded HEVC clip is [U].
- Hashing, SHA-1 through the content URI, S14 (64 × 4 MB files, after a 4.5 GB filler left 207 MB in the page cache): 1 thread 150 MB/s (38 files/s), 2: 379, 4: 617 (154 files/s), 8: 821. A 1 GB video: 446 MB/s. Cached second pass: 232, 386, 617, 764; CPU limit 1271 MB/s per core. [M] **4 threads** gets 75% of 8.

## 8. Memory of a streamed 100 MB multipart upload

Digest while sending, 64 KB buffer: peak over base +0.2 MB Java heap and +0.3 MB PSS (E11), +0.5 and +0.4 MB (S14). The control that loads the file into an array: +103 MB. A mismatch thrown before the final boundary reached the server as an aborted request with every body byte and no end. Digest cost: 80 to 160 ms CPU per 100 MB. [M]

## 9. Token key with the screen locked

A key without user presence decrypts in a background job with a secure lock screen locked and the screen off (E14, 73 ms). A key with `setUnlockedDeviceRequired` fails there. On S14 the key is in the TEE and was read in a background job with the secure lock screen locked (16 to 36 ms in the unlocked runs). **After a reboot nothing runs until the first unlock**: the persisted job waited ("no-component") and ran at unlock. [M]

## 10. Auth Tab

S14: Chrome 158 is the Custom Tabs provider and `isAuthTabSupported` is true. [M] The check returns null without a `<queries>` entry for the Custom Tabs service: the first build hit this. X16 [U].

## What 4.5 must change

1. **"System's network constraints never fire for a server on Wi-Fi without validated internet" is wrong for `NetworkRequest`.** Use `setRequiredNetwork` without `VALIDATED` for every job, with `NOT_METERED` when the Wi-Fi rule applies. The "Server or network back" row becomes a real promise on every supported version.
2. **The same-second edit is invisible.** The sentence "when only the generation moved … an edit in the same second can leave size and time unchanged" assumes the generation moves; it does not. Protection is the hash computed while sending plus the mismatch path, and reading `fstat` (nanosecond time) before and after hashing. [I for `fstat`] Once hashed and uploaded, a later same-second edit is found only by a full re-hash; accept it.
3. **Partial access:** the existing rule (compare the visible set) is required, and also after every picker result, because generation never reports newly granted photos.
4. **Version change:** ids are new as well, so the match is by name, path, size and time; never by id, and the stored generation must be discarded.
5. **Successor:** not "enqueued, on leaving the system decides". It is a job started while visible that holds the uploader. On Android 15 and later our process loses network about 5 s after leaving without one. [M on 16, I on 15]
6. **Task Manager Stop is not force stop.** It kills the process and the user-initiated job; content, periodic and delayed jobs go on. Only force stop (and reboot for the content job) removes triggers. Status must not say backup is dead after a Task Manager stop.
7. **Re-arm on every path**: end of job, `onStopJob`, process start, `BOOT_COMPLETED`, package replaced.
8. **Periodic "hourly request"** costs sessions and is batched. Outside the active bucket promise "within hours", not "as often as the bucket allows".
9. **Stop reasons:** unknown on Android 11; Task Manager kills give none (read `ApplicationExitInfo`: reason 10, "STOP APP"); ignore `CANCELLED_BY_APP` produced by our own re-arm.
10. **Finding 5** is confirmed and stronger: the header never saves bandwidth on HTTP/1.1. Do not add `Connection: close` on the server (502 behind nginx).
11. Transfer scheduling failure is a return value; check it, and fall back to a regular job.

## Recommended mechanisms

| Need | Mechanism | Numbers to design with |
| --- | --- | --- |
| App open | In process | – |
| Left while uploading | Regular job `U`, network by `NetworkRequest`, scheduled when uploading starts | 0 s gap. Battery: 20 min per hour on 16, 30 min per run on 14; charging: 30 min per run |
| "Back up now", first backup, 34+ | User-initiated job, scheduled while visible, notification in `onStartJob` | 6 to 12 h per run; restarts by itself after network loss and kill |
| The same, 30 to 33 | `dataSync` service started while visible | No limit below 15 |
| New photo | Content job `C`: hand work to `U`, re-arm `C` with the same id as its last act, finish under 1 s. Update delay 15 s, max delay 60 s (or the user's delay) | Active bucket: delay + 2 s. Other buckets: seconds if another job runs, else 31 min or more |
| Periodic | One persisted job, 6 h on battery; a second with charging, hourly | Survives reboot and Task Manager Stop |
| Server or network back | `U` left pending with its `NetworkRequest` | 4 to 5 s after Wi-Fi returns, active bucket |
| Hashing | 4 threads, 64 KB buffers; 1 when screen off | 150 to 600 MB/s |

Keep one upload session as long as possible instead of many short ones: sessions are the scarcest quota in rare and working set.

## Incident

Five of my emulators uploading at 1 MB/s overflowed the Wi-Fi daemon (`netsimd`) that all emulators on a Mac share; every emulator on the machine crashed at 11:02:46, including `emulator-5560` and `gna_proto`, which belong to other sessions and were not restarted by me. I had also installed, and at once removed, the spike app on `gna_proto`, because a port race gave it the serial I expected. Since then `tools/emu.sh` gives each spike AVD its own daemon and `tools/sp.py` refuses any emulator that is not `gna_spike*`.

## Untested or pending

- **Pending:** everything on X16: HyperOS autostart and battery rules, its transfer job, Auth Tab. Needs the install confirmed on the tablet once.
- Any physical phone **on battery**, real Doze overnight, One UI "sleeping apps", a real recents swipe by finger (the task was removed by command).
- Transfer runs longer than 47 min; the 6 h and 12 h limits; the 6 h service limit at its real length.
- Frequent bucket durations; batching on a phone in daily use over hours (working set photo 3 on S14 was lost to a USB drop); Android 12, 13 and 15.
- Expedited job quota (30 min a day active, [C]); WorkManager with a custom network request; VPN; captive portals; local-network permission.
- A really transcoded HEVC clip; SD cards; cloud-only photos; `MANAGE_MEDIA`.
- A server behind Caddy or Traefik; TLS; HTTP/2 through Cloudflare.
