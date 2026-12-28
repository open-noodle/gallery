# iOS backup: a photo that reads as empty

## The problem

The Backup page said "Your server has trouble taking photos" while the server was healthy. Five uploads in a row had been
answered 400, each with a request of about the size of the upload form alone. The server answers 400 "File is empty" for a
zero-byte file, so the files were very likely empty (the response text was not captured). `UploadRun` stops after five
refusals in a row, so a handful of such photos stopped everything behind them.

## Cause in the app

A reading from PhotoKit can end without an error and without a byte. The app took that for a photo of zero bytes: it got the
checksum of no bytes, was staged, sent and refused. Refusals count towards server trouble.

Which photos read so on a real phone, and why, is not known. A simulator does it for an original that is zero bytes on disk.

## Change

An empty reading is a reading that failed, both where photos are hashed (`PhotoFiles`) and where they are read to be sent
(`Preparing`):

- **Photo or video:** "This device could not read it" (or "iCloud did not give it" when it was fetched). It gets no checksum,
  is never sent, counts as no refusal, and is read again with the usual backoff, up to once a day.
- **Video of a Live Photo:** as a missing video: the photo waits for the user, who may back it up without its motion.
- **Upload extension:** makes no job for an empty file.

A photo an earlier build hashed as empty heals by itself: the next reading that gives bytes is hashed again. Because a photo
without a checksum, or with that of no bytes, matches nothing on the server, Free up space never offers it.

How other refusals count is unchanged: five in a row still stop the run.

## Pairings

No server or API change.
