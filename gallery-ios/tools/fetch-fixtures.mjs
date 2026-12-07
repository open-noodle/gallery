#!/usr/bin/env node
// The bench's photos, fetched from the public demo server: node tools/fetch-fixtures.mjs [OUT]
//
// prototypes/native-ios/fx/fixtures.json and map.json are in git; the pictures they name are not (about 72 MB). This finds
// each photo on the demo by its original file name and writes the layout the bench reads, into OUT (default: that fx folder):
//   t/K.webp  the server's thumbnail          p/K.webp  its preview, as WebP, 1440 points at most
//   v/K.mp4   a video's first 14 s, or a Live Photo's first 2.5 s, 960 by 540 at most
//   f/N.webp  person N's face, 220 points square
// A photo marked `extra` is a burst frame the demo does not have: a slightly cropped copy of the photo whose `burst` lists it.
// It signs in with the demo's public demo login (no secrets). macOS only: needs cwebp (brew install webp), sips and avconvert.
// Fails, naming them, when the demo lacks a photo, a clip or a face. FX_SERVER points it at another demo.
import { execFile } from "node:child_process";
import {
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const run = promisify(execFile);
const here = dirname(fileURLToPath(import.meta.url));
const source = resolve(here, "../../prototypes/native-ios/fx");
const out = resolve(process.argv[2] ?? source);
const server =
  (process.env.FX_SERVER ?? "https://demo.opennoodle.de").replace(/\/$/, "") +
  "/api";
const fixtures = JSON.parse(
  readFileSync(join(source, "fixtures.json"), "utf8"),
);

for (const tool of ["cwebp", "sips", "avconvert"]) {
  await run("/bin/sh", ["-c", `command -v ${tool}`]).catch(() => {
    console.error(
      `fetch-fixtures: ${tool} is missing${tool === "cwebp" ? " (brew install webp)" : ""}`,
    );
    process.exit(1);
  });
}

const login = await fetch(server + "/auth/demo-login", { method: "POST" });
if (!login.ok) {
  console.error(
    `fetch-fixtures: ${server}/auth/demo-login answered ${login.status}; the server needs demo mode`,
  );
  process.exit(1);
}
const { accessToken } = await login.json();

async function get(path, attempt = 0) {
  const r = await fetch(server + path, {
    headers: { Authorization: "Bearer " + accessToken },
  });
  if (r.ok) {
    return r;
  }
  if (r.status >= 500 && attempt < 3) {
    await new Promise((done) => setTimeout(done, 1000 * (attempt + 1)));
    return get(path, attempt + 1);
  }
  throw new Error(`${path}: ${r.status}`);
}
const json = async (path) => (await get(path)).json();
const bytes = async (path) =>
  Buffer.from(await (await get(path)).arrayBuffer());

/** Runs `work` over `items`, `width` at a time, in order. */
async function each(items, width, work) {
  const results = [];
  let next = 0;
  await Promise.all(
    Array.from({ length: width }, async () => {
      while (next < items.length) {
        const k = next++;
        results[k] = await work(items[k], k);
      }
    }),
  );
  return results;
}

// Everything the demo user sees on the timeline, shared spaces included, by original file name.
const query = "visibility=timeline&withStacked=true&withSharedSpaces=true";
const buckets = await json("/timeline/buckets?" + query);
const ids = (
  await each(buckets, 8, (b) =>
    json(`/timeline/bucket?timeBucket=${b.timeBucket}&${query}`),
  )
).flatMap((b) => b.id);
const assets = await each(ids, 12, (id) => json("/assets/" + id));
const byName = new Map();
for (const a of assets) {
  byName.set(a.originalFileName, [
    ...(byName.get(a.originalFileName) ?? []),
    a,
  ]);
}

const photos = fixtures.photos.filter((p) => !p.extra);
const missing = [];
const found = new Map();
for (const p of photos) {
  const all = byName.get(p.file) ?? [];
  // Two of one name: the one that looks the same.
  const a = all.length > 1 ? all.find((x) => x.thumbhash === p.hash) : all[0];
  if (!a) {
    missing.push(p.file);
  } else if (p.motion && !a.livePhotoVideoId) {
    missing.push(`${p.file} (its Live Photo clip)`);
  } else if (p.video && a.type !== "VIDEO") {
    missing.push(`${p.file} (a photo on the demo, a video here)`);
  } else {
    found.set(p.k, a);
  }
}
const faces = new Set(
  assets.flatMap((a) => (a.people ?? []).map((person) => person.id)),
);
for (const person of fixtures.people) {
  if (!faces.has(person.id)) {
    missing.push(`the face of ${person.name} (${person.id})`);
  }
}
if (missing.length > 0) {
  const on = process.env.GITHUB_ACTIONS ? "::error::" : "";
  console.error(
    `${on}fetch-fixtures: ${server.replace(/\/api$/, "")} lacks ${missing.length} of what fixtures.json names:`,
  );
  for (const m of missing) {
    console.error("  " + m);
  }
  process.exit(1);
}

for (const d of ["t", "p", "v", "f"]) {
  mkdirSync(join(out, d), { recursive: true });
}
const scratch = mkdtempSync(join(tmpdir(), "fx-"));
const webp = (from, to, ...args) =>
  run("cwebp", ["-quiet", ...args, from, "-o", to]);
async function size(file) {
  const { stdout } = await run("sips", [
    "-g",
    "pixelWidth",
    "-g",
    "pixelHeight",
    file,
  ]);
  const [w, h] = [/pixelWidth: (\d+)/, /pixelHeight: (\d+)/].map((r) =>
    Number(stdout.match(r)[1]),
  );
  return { w, h };
}

await each(photos, 8, async (p) => {
  const a = found.get(p.k);
  const thumb = await get(`/assets/${a.id}/thumbnail?size=thumbnail`);
  const t = join(out, `t/${p.k}.webp`);
  if (thumb.headers.get("content-type") === "image/webp") {
    writeFileSync(t, Buffer.from(await thumb.arrayBuffer()));
  } else {
    const raw = join(scratch, `${p.k}.t`);
    writeFileSync(raw, Buffer.from(await thumb.arrayBuffer()));
    await webp(raw, t, "-q", "78");
  }
  const preview = join(scratch, `${p.k}.p`);
  writeFileSync(preview, await bytes(`/assets/${a.id}/thumbnail?size=preview`));
  // At most 1440 points on its long side, as the bench was written against.
  const { w, h } = await size(preview);
  const fit = Math.min(1, 1440 / Math.max(w, h));
  const resize =
    fit < 1
      ? ["-resize", `${Math.round(w * fit)}`, `${Math.round(h * fit)}`]
      : [];
  await webp(preview, join(out, `p/${p.k}.webp`), "-q", "70", ...resize);
  const clip = p.motion ? a.livePhotoVideoId : p.video ? a.id : null;
  if (clip) {
    const raw = join(scratch, `${p.k}.mp4`);
    writeFileSync(raw, await bytes(`/assets/${clip}/video/playback`));
    const to = join(out, `v/${p.k}.mp4`);
    rmSync(to, { force: true });
    await run("avconvert", [
      "-s",
      raw,
      "-o",
      to,
      "-p",
      "Preset960x540",
      "--duration",
      p.video ? "14" : "2.5",
      "--replace",
    ]);
  }
});

// Burst frames: the photo a moment earlier or later, drawn as a crop of 88 to 94 % of it, off-centre by an amount fixed by K.
const base = new Map(
  fixtures.photos.flatMap((p) => (p.burst ?? []).map((k) => [k, p.k])),
);
await each(
  fixtures.photos.filter((p) => p.extra),
  8,
  async (p) => {
    const i = base.get(p.k);
    if (i === undefined) {
      throw new Error(`burst frame ${p.k} belongs to no photo`);
    }
    const zoom = [0.88, 0.91, 0.94][p.k % 3];
    const dx = (((p.k * 37) % 21) - 10) / 10;
    const dy = (((p.k * 53) % 21) - 10) / 10;
    for (const [d, q] of [
      ["t", "78"],
      ["p", "76"],
    ]) {
      const from = join(out, `${d}/${i}.webp`);
      const { w, h } = await size(from);
      const cw = Math.round(w * zoom);
      const ch = Math.round(h * zoom);
      const ox = Math.round(((w - cw) / 2) * (1 + dx));
      const oy = Math.round(((h - ch) / 2) * (1 + dy));
      await webp(
        from,
        join(out, `${d}/${p.k}.webp`),
        "-q",
        q,
        "-crop",
        `${ox}`,
        `${oy}`,
        `${cw}`,
        `${ch}`,
        "-resize",
        `${w}`,
        `${h}`,
      );
    }
  },
);

await each(fixtures.people, 8, async (person, n) => {
  const raw = join(scratch, `face-${n}`);
  writeFileSync(raw, await bytes(`/people/${person.id}/thumbnail`));
  const { w, h } = await size(raw);
  const side = Math.min(w, h);
  const crop = [
    "-crop",
    `${Math.floor((w - side) / 2)}`,
    `${Math.floor((h - side) / 2)}`,
    `${side}`,
    `${side}`,
  ];
  await webp(
    raw,
    join(out, `f/${n}.webp`),
    "-q",
    "80",
    ...crop,
    "-resize",
    "220",
    "220",
  );
});

rmSync(scratch, { recursive: true, force: true });
if (out !== source) {
  for (const f of ["fixtures.json", "map.json"]) {
    copyFileSync(join(source, f), join(out, f));
  }
}
const count = (d) =>
  fixtures.photos.filter((p) => existsSync(join(out, `${d}/${p.k}.webp`)))
    .length;
console.log(
  `fetch-fixtures: ${count("t")} thumbnails, ${count("p")} previews, ${fixtures.people.length} faces in ${out}`,
);
