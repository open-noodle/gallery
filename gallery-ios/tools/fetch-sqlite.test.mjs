import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { release } from "./fetch-sqlite.mjs";

const read = (path) => readFileSync(new URL(path, import.meta.url), "utf8");

test("the README and SchemaTests name the release the script fetches", () => {
  const readme = read("../Sources/CSQLite/README.md");
  for (const value of [release.version, release.url, release.archive]) assert.ok(readme.includes(value), value);
  assert.ok(read("../Tests/CoreDBTests/SchemaTests.swift").includes(`["${release.version}"]`));
});

test("every file the build needs has a hash", () => {
  assert.deepEqual(Object.keys(release.files).sort(), ["include/sqlite3.h", "sqlite3.c"]);
  for (const hash of Object.values(release.files)) assert.match(hash, /^[0-9a-f]{64}$/);
});
