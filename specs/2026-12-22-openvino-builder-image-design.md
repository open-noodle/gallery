# Prebuilt OpenVINO builder image

## Why

Immich's `machine-learning/Dockerfile` compiles onnxruntime from source in its `builder-openvino` stage. That took 36 to
53 minutes in recent releases, and a release waits for it: the 4.0.0-based pre-release had its server image ready 54
minutes before it could be published.

## Decisions

**The Dockerfile stays Immich's text.** BuildKit replaces a stage with a named build context of the same name, also when
the stage is reached through `FROM builder-${DEVICE}`, and keeps the image's environment and working directory (checked
with BuildKit 0.35.2). A separate workflow builds that stage and pushes it as `gallery-ml:builder-openvino-<hash>`. The
release workflows pass it back, and compile as before when it is missing.

**The hash covers what the stage uses**: its text, the lines before the first stage, and the files it mounts. The base
image and the uv image are pinned by digest in that text. If the stage ever copies local files or uses an unpinned
image, the hash script fails and the releases compile. Immich stamps its version into `pyproject.toml` and `uv.lock` on
every release. The hash leaves that version out, or every Immich release would bring the compile back. The stage does
not install the project itself, so the version cannot affect it.

**It never runs on a pull request.** Whatever it pushes ends up in a published image. It runs on pushes to `main`,
`release/*` and `rebase/**` and on manual dispatch, all of which need write access. The release pins the digest it found.

**`docker.yml` still compiles.** It calls a reusable workflow of Immich's that has no input for build contexts, and
copying it into the fork would cost more at each rebase than the wait.

## Release timing stays as it is

Publishing Gallery release candidates while Immich still tests its own was considered, to have a stable release sooner.
The maintainer decided against it: every report would first need sorting into fork bugs and Immich bugs, many of which
Immich is about to fix. Five of the six big Immich releases from 3.0 to 4.0 got a patch within four days. People who
switch in the meantime get an explanation and lose nothing (`specs/2026-12-22-safe-switching-design.md`).
