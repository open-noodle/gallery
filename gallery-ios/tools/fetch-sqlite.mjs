#!/usr/bin/env node
// Puts the SQLite amalgamation the app is built with into Sources/CSQLite (not in git): the release in Sources/CSQLite/README.md,
// checked against the SHA3-256 sqlite.org publishes for it. A copy already there that matches is kept, so it downloads once.
//   node tools/fetch-sqlite.mjs
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync, copyFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

// Raising it: the version, the archive's URL and its SHA3-256 from https://sqlite.org/download.html, then the two files' own, which
// this prints when they differ. Keep README.md and the version in SchemaTests in step.
export const release = {
  version: "3.54.1",
  url: "https://sqlite.org/2026/sqlite-amalgamation-3540100.zip",
  archive: "92281c86e2957f9b9305890f9ac04204caa7b677cc868dc326d942689df28e30",
  files: {
    "sqlite3.c": "e2b869d3003b33c942b7dd7063604fbc53553e1b66609570df39b9b7b558ee81",
    "include/sqlite3.h": "15ef3f5dbc4a7a980f828fa0d1e473cee5a124e7bb77e9bc70fc0bfa3f9a2af8",
  },
};

const sha3 = (bytes) => createHash("sha3-256").update(bytes).digest("hex");
const target = resolve(dirname(fileURLToPath(import.meta.url)), "../Sources/CSQLite");

function present() {
  return Object.entries(release.files).every(([name, hash]) => {
    const path = join(target, name);
    return existsSync(path) && sha3(readFileSync(path)) === hash;
  });
}

async function fetchRelease() {
  let bytes;
  for (let attempt = 1; ; attempt++) {
    try {
      const response = await fetch(release.url);
      if (!response.ok) throw new Error(`${response.status} ${response.statusText}`);
      bytes = Buffer.from(await response.arrayBuffer());
      break;
    } catch (error) {
      if (attempt === 3) throw new Error(`SQLite ${release.version} could not be downloaded from ${release.url}: ${error.message}`);
      await new Promise((done) => setTimeout(done, attempt * 2000));
    }
  }
  const got = sha3(bytes);
  if (got !== release.archive) {
    throw new Error(`${release.url} is not the published archive: SHA3-256 ${got}, expected ${release.archive}`);
  }
  const scratch = mkdtempSync(join(tmpdir(), "sqlite-"));
  try {
    writeFileSync(join(scratch, "sqlite.zip"), bytes);
    execFileSync("unzip", ["-q", "-j", "-o", join(scratch, "sqlite.zip"), "*/sqlite3.c", "*/sqlite3.h", "-d", scratch]);
    for (const [name, hash] of Object.entries(release.files)) {
      const from = join(scratch, name.split("/").pop());
      const own = sha3(readFileSync(from));
      if (own !== hash) throw new Error(`${name} in the archive has SHA3-256 ${own}, release.files says ${hash}`);
      mkdirSync(dirname(join(target, name)), { recursive: true });
      copyFileSync(from, join(target, name));
    }
  } finally {
    rmSync(scratch, { recursive: true, force: true });
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  if (!present()) {
    await fetchRelease();
    console.log(`SQLite ${release.version} into Sources/CSQLite`);
  }
}
