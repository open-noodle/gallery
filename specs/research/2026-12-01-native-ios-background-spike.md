# Native iOS: what background upload may do (spike 9a)

For `specs/2026-12-01-native-ios-app-design.md` 4.5 and slice 9. Throwaway code in `prototypes/native-ios-backup-spike/`. iPad Air 11 (M4), iOS 27.2.1, on USB, Wi-Fi, development build, 2026-12-01. **[M]** measured here, **[D]** Apple's documentation, **[R]** reported by others, **[U]** untested. A run on a cable with a development build is the friendly case.

## The system's upload extension (iOS 27)

| Question | Answer |
| --- | --- |
| Is the built-in address (`BackgroundUploadURLBase`) enforced? | **No [M].** It said `https://opennoodle.de`; eight uploads went to `http://192.168.178.138:8899`. Apple says it is required "for network access validation" [D]. Others report it only decides whether a connection is there [R] or that it blocks self-hosted apps [R]. A store or TestFlight build was not tried [U]. Apple could start enforcing it |
| What is the body? | The bare file, `application/octet-stream`, with `Content-Length` [M] |
| Our headers and cookie? | Arrive, also over plain HTTP to a private address [M]. The sender is `assetsd`, not our app |
| How soon after enabling? | The extension was called in under a second, all eight files were there 5 s later [M] |
| Results | Called again 4 s later; state, our response headers (`x-gallery-asset-id`) and the resource were there; acknowledged [M] |
| Job limit | 200 [M] |
| Edited photo | Original and edited render are separate resources; both can be sent [M] |
| May the app see or cancel jobs? | It may fetch them [M]. There were none running to cancel [U] |
| Enabling twice | Error 3202; check `uploadJobExtensionEnabled` first [M] |
| Preflight | Apple says the server gets `OPTIONS` and should answer 501 when it does not support resumable uploads [D]. None was sent for these small files; the request carried `Upload-Complete: ?1`, `Upload-Draft-Interop-Version: 6` [M] |
| A new photo after the app was swiped away | **Uploaded, app never opened [M].** Screenshot: job 4 s after it was taken, bytes about 8 s after. Live Photo: job 9 s after, photo and video about 14 s after, results back 2 s later. Test mode was on |
| The same without test mode, iCloud Photos on | **Uploaded [M].** Three Live Photos (six files): jobs 19 to 23 s after they were taken, everything there within about 28 s, results 1 s later. The app had not been opened since; locked around that time, not known to the second |
| Over hours, on battery, taken while locked for long, TestFlight build | [U] |
| Live Photo | Two resources, two jobs, both arrived [M] |
| iCloud Photos on | Works [M]; others report that the extension is never called [R] |
| Photos only in iCloud | Reported as not uploaded [R, page not readable to us]. [U] |
| Test mode | Settings, Developer, Resource Upload Test Mode lifts limits for development builds [D]. It was on for everything in this table unless a row says otherwise (owner) |

## Continued task ("Back up now")

Submitted in front, then Settings opened over it: 150 requests of 500 KB over 5 min 24 s, the rest of it in the background, largest gap 3 s, finished by itself [M]. `submit` is deprecated in 27 for a call that reports all errors. Longer runs, low power, a locked screen and the user cancelling: [U].

## Background `URLSession`

30 files of 4 MB handed over, the app killed with a signal 1.5 s later: all 30 arrived, the last within 3 s, and the system started the app in the background to deliver the results [M]. A kill by signal is not a swipe in the app switcher, which the documentation treats differently [U].

## Refresh and processing tasks

Submitted, not seen to run yet [U].
