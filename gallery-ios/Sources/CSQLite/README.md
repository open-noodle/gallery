# SQLite

The SQLite amalgamation, unchanged, for the Mac, the simulator and devices alike. Public domain. It is not in git:
`node tools/fetch-sqlite.mjs` downloads it and checks it against the SHA3-256 below; the build scripts and CI run it.

| | |
| --- | --- |
| Version | 3.54.1 (2026-10-16) |
| From | https://sqlite.org/2026/sqlite-amalgamation-3540100.zip |
| SHA3-256 of the archive, as published on https://sqlite.org/download.html | `92281c86e2957f9b9305890f9ac04204caa7b677cc868dc326d942689df28e30` |
| Files taken | `sqlite3.c`, `include/sqlite3.h` |

What it is compiled with is in `modules.json`. `include/CSQLite.h` is ours.

To raise it: change the version, URL and archive hash in `tools/fetch-sqlite.mjs`, run it, and put the two files' hashes it
reports there; then this table and the version in `SchemaTests`, and run the tests: several pin query plans. Not below 3.51.3,
whose predecessors can corrupt a write-ahead log.
