import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { describe, it } from "node:test";

import { openvinoBuilderTag } from "./openvino-builder-tag.mjs";

const context = new URL("../../machine-learning/", import.meta.url);
const read = (file) => readFileSync(new URL(file, context), "utf8");
const dockerfile = read("Dockerfile");
const tag = openvinoBuilderTag(dockerfile, read);

const tagWith = (file, edit) =>
  openvinoBuilderTag(
    file === "Dockerfile" ? edit(dockerfile) : dockerfile,
    (name) => {
      const text = read(name);
      if (name !== file) return text;
      assert.notEqual(edit(text), text);
      return edit(text);
    },
  );

describe("openvinoBuilderTag", () => {
  it("hashes the real Dockerfile to a valid image tag", () => {
    assert.match(tag, /^builder-openvino-[0-9a-f]{64}$/);
  });

  it("changes when the stage or a file it reads changes", () => {
    const edits = [
      [
        "Dockerfile",
        (text) =>
          text.replace('ONNXRUNTIME_VERSION="v', 'ONNXRUNTIME_VERSION="v9'),
      ],
      ["uv.lock", (text) => `${text}\n# changed`],
      ["pyproject.toml", (text) => `${text}\n# changed`],
    ];
    for (const [file, edit] of edits) {
      assert.notEqual(tagWith(file, edit), tag, file);
    }
  });

  it("ignores other stages and the project's own version", () => {
    const stamp = (text) =>
      text.replaceAll(/^version = "\d+\.\d+\.\d+"$/gm, 'version = "99.0.0"');
    const lockStamp = (text) =>
      text.replace(/(name = "immich-ml"\nversion = )".*"/, '$1"99.0.0"');
    assert.equal(
      tagWith("Dockerfile", (text) => `${text}\nRUN true`),
      tag,
    );
    assert.equal(tagWith("pyproject.toml", stamp), tag);
    assert.equal(tagWith("uv.lock", lockStamp), tag);
  });

  it("refuses inputs the hash would miss", () => {
    const inStage = (line) => (text) =>
      text.replace(
        "WORKDIR /code/onnxruntime\n",
        `${line}\nWORKDIR /code/onnxruntime\n`,
      );
    assert.throws(
      () => tagWith("Dockerfile", inStage("COPY scripts /scripts")),
      /local files/,
    );
    assert.throws(
      () => tagWith("Dockerfile", inStage("COPY --from=builder-cpu /a /b")),
      /not pinned by digest/,
    );
    assert.throws(
      () =>
        tagWith("Dockerfile", (text) =>
          text.replaceAll("AS builder-openvino", "AS gone"),
        ),
      /No builder-openvino stage/,
    );
  });
});
