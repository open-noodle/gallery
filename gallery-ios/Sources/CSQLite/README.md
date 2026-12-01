# SQLite

The SQLite amalgamation, unchanged, for the Mac, the simulator and devices alike (spec 3.6). Public domain.

| | |
| --- | --- |
| Version | 3.54.1 (2026-10-16) |
| From | https://sqlite.org/2026/sqlite-amalgamation-3540100.zip |
| SHA3-256 of the archive, as published on https://sqlite.org/download.html | `92281c86e2957f9b9305890f9ac04204caa7b677cc868dc326d942689df28e30` |
| Files taken | `sqlite3.c`, `include/sqlite3.h` |

What it is compiled with is in `modules.json`. `include/CSQLite.h` is ours.

To raise it: download into an empty folder, compare `openssl dgst -sha3-256` with the page, replace the two files, this table
and the version in `SchemaTests`, and run the tests: several pin query plans. Not below 3.51.3, whose predecessors can corrupt
a write-ahead log.
