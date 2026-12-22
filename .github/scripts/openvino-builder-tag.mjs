// Prints the image tag of the prebuilt `builder-openvino` stage: a hash of everything that stage reads.
// See specs/2026-12-22-fast-catch-up-design.md, "OpenVINO builder image".
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";

const STAGE = "builder-openvino";

// Immich stamps its own version into both files on every release. The stage installs dependencies only
// (--no-install-project), so that version cannot change the result and must not change the tag.
const withoutProjectVersion = {
  "pyproject.toml": (text) => text.replace(/^version = ".*"$/m, ""),
  "uv.lock": (text) =>
    text.replace(/(^name = "immich-ml"\n)version = ".*"$/m, "$1"),
};

export function openvinoBuilderTag(dockerfile, readFile) {
  const [preamble, ...stages] = dockerfile.split(/^(?=FROM )/m);
  const stage = stages.find((text) =>
    new RegExp(`^FROM \\S+ AS ${STAGE}$`, "m").test(text),
  );
  if (!stage) throw new Error(`No ${STAGE} stage in the Dockerfile`);

  // The hash is only right when every input is pinned in the text or is one of the files read below.
  const images = [
    ...stage.matchAll(/^FROM (\S+)|--from=(\S+)|[,=]from=([^,\s]+)/gm),
  ];
  for (const [, base, copied, mounted] of images) {
    const image = base ?? copied ?? mounted;
    if (!/@sha256:[0-9a-f]{64}$/.test(image)) {
      throw new Error(`${STAGE} uses ${image}, which is not pinned by digest`);
    }
  }
  if (/^\s*(COPY|ADD) (?!.*--from=)/m.test(stage)) {
    throw new Error(
      `${STAGE} copies local files, which the tag does not cover`,
    );
  }

  const hash = createHash("sha256").update(preamble).update(stage);
  for (const [, source] of stage.matchAll(/\bsource=([^,\s]+)/g)) {
    const normalize = withoutProjectVersion[source] ?? ((text) => text);
    hash.update(`\0${source}\0`).update(normalize(readFile(source)));
  }
  return `${STAGE}-${hash.digest("hex")}`;
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const context = process.argv[2] ?? "machine-learning";
  const read = (file) => readFileSync(path.join(context, file), "utf8");
  console.log(openvinoBuilderTag(read("Dockerfile"), read));
}
