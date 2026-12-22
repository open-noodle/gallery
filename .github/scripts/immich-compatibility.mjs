#!/usr/bin/env node

// Writes docs/src/data/immich-compatibility.json: which Immich databases the published Gallery releases open. The
// switching guides render it, so their version limits follow releases. main runs ahead of them: it moves to a new Immich
// days before a Gallery release does.
//
// A Gallery release opens the database of any Immich release whose migrations it ships, whatever its version number.

import { writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";

const GALLERY = "open-noodle/gallery";
const IMMICH = "immich-app/immich";
const OUTPUT = new URL(
  "../../docs/src/data/immich-compatibility.json",
  import.meta.url,
);

const parse = (tag) => {
  const match = /^v(\d+)\.(\d+)\.(\d+)(?:-rc\.(\d+))?$/.exec(tag);
  // A final release sorts after its candidates.
  return match && [...match.slice(1, 4), match[4] ?? Infinity].map(Number);
};

export const compareTags = (a, b) => {
  const [left, right] = [parse(a), parse(b)];
  const index = left.findIndex((part, i) => part !== right[i]);
  return index === -1 ? 0 : left[index] - right[index];
};

const major = (tag) => parse(tag)[0];

// The releases a new user can choose from: the newest stable one of each major version since 5, when Gallery's numbers
// left Immich's, and the newest pre-release while it is ahead of every stable one.
export const selectReleases = (releases) => {
  const known = releases
    .filter(({ draft, tag_name }) => !draft && parse(tag_name))
    .sort((a, b) => compareTags(b.tag_name, a.tag_name));
  const stable = known.filter(({ prerelease }) => !prerelease);
  const newest = stable.filter(
    ({ tag_name }, i) =>
      major(tag_name) >= 5 &&
      stable.findIndex((it) => major(it.tag_name) === major(tag_name)) === i,
  );
  return known[0]?.prerelease ? [known[0], ...newest] : newest;
};

// The newest Immich release, from the base up, whose migrations are all in `shipped`.
export const findNewestSupported = async (
  base,
  immichTags,
  shipped,
  getMigrations,
) => {
  let newest = base;
  for (const tag of immichTags
    .filter((it) => compareTags(it, base) > 0)
    .sort(compareTags)) {
    const migrations = await getMigrations(IMMICH, tag);
    if (!migrations.every((name) => shipped.includes(name))) {
      break;
    }
    newest = tag;
  }
  return newest;
};

export const buildTable = async (github) => {
  const immichReleases = await github.getReleases(IMMICH);
  const immichTags = immichReleases
    .filter(
      ({ draft, prerelease, tag_name }) =>
        !draft && !prerelease && parse(tag_name),
    )
    .map(({ tag_name }) => tag_name);

  const table = [];
  for (const { tag_name, prerelease } of selectReleases(
    await github.getReleases(GALLERY),
  )) {
    const base = `v${await github.getBase(tag_name)}`;
    const shipped = await github.getMigrations(GALLERY, tag_name);
    table.push({
      gallery: tag_name,
      prerelease,
      base,
      newestImmich: await findNewestSupported(
        base,
        immichTags,
        shipped,
        github.getMigrations,
      ),
    });
  }
  if (table.length === 0) {
    throw new Error("No published Gallery release found");
  }
  return table;
};

const createGitHub = (token) => {
  const get = async (path) => {
    const response = await fetch(`https://api.github.com/repos/${path}`, {
      headers: token ? { authorization: `Bearer ${token}` } : {},
    });
    if (!response.ok) {
      throw new Error(`GitHub answered ${response.status} for ${path}`);
    }
    return response.json();
  };
  return {
    getReleases: async (repo) => {
      const releases = [];
      for (let page = 1; releases.length === (page - 1) * 100; page++) {
        releases.push(
          ...(await get(`${repo}/releases?per_page=100&page=${page}`)),
        );
      }
      return releases;
    },
    getMigrations: async (repo, tag) => {
      const { tree } = await get(
        `${repo}/git/trees/${tag}:server/src/schema/migrations`,
      );
      return tree.map(({ path }) => path).filter((it) => it.endsWith(".ts"));
    },
    getBase: async (tag) => {
      const { content } = await get(
        `${GALLERY}/contents/branding/config.json?ref=${tag}`,
      );
      return JSON.parse(Buffer.from(content, "base64").toString()).upstream
        .version;
    },
  };
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const table = await buildTable(createGitHub(process.env.GH_TOKEN));
  await writeFile(OUTPUT, `${JSON.stringify(table, null, 2)}\n`);
  console.log(table);
}
