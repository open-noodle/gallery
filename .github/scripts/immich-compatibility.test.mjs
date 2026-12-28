import assert from "node:assert/strict";
import test from "node:test";

import {
  buildTable,
  compareTags,
  selectReleases,
} from "./immich-compatibility.mjs";

const release = (tag_name) => ({
  tag_name,
  draft: false,
  prerelease: tag_name.includes("-rc."),
});

// What was published on 22 December 2026, when users on Immich 4 were told to switch to v5.
const gallery = [
  "v6.0.0-rc.1",
  "v6.0.0-rc.0",
  "v5.12.0",
  "v5.12.0-rc.2",
  "v5.11.2",
  "v4.55.2",
];
const immich = [
  "v4.0.1",
  "v4.0.0",
  "v4.0.0-rc.3",
  "v3.4.3",
  "v3.4.2",
  "v3.4.1",
];
const bases = { "v6.0.0-rc.1": "4.0.1", "v5.12.0": "3.4.2" };
const github = {
  getReleases: async (repo) =>
    (repo.startsWith("immich-app") ? immich : gallery).map(release),
  getBase: async (tag) => bases[tag],
  getMigrations: async (_repo, tag) =>
    ["v4.0.1", "v4.0.0", "v6.0.0-rc.1"].includes(tag)
      ? ["1-A.ts", "2-B.ts"]
      : ["1-A.ts"],
};

test("orders candidates before their release", () => {
  assert.deepEqual(
    ["v6.0.0", "v5.12.0", "v6.0.0-rc.10", "v6.0.0-rc.2"].sort(compareTags),
    ["v5.12.0", "v6.0.0-rc.2", "v6.0.0-rc.10", "v6.0.0"],
  );
});

test("a higher Immich with the same migrations is supported, one with new migrations is not", async () => {
  assert.deepEqual(await buildTable(github), [
    {
      gallery: "v6.0.0-rc.1",
      prerelease: true,
      base: "v4.0.1",
      newestImmich: "v4.0.1",
    },
    {
      gallery: "v5.12.0",
      prerelease: false,
      base: "v3.4.2",
      newestImmich: "v3.4.3",
    },
  ]);
});

test("a pre-release disappears once its stable release is out, and older majors stay", () => {
  assert.deepEqual(
    selectReleases([...gallery, "v6.0.0"].map(release)).map(
      ({ tag_name }) => tag_name,
    ),
    ["v6.0.0", "v5.12.0"],
  );
});

test("refuses to write an empty table", async () => {
  await assert.rejects(buildTable({ ...github, getReleases: async () => [] }));
});
