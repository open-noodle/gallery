---
title: Directories
---

# Repository folder structure

Our [GitHub Repository](https://github.com/open-noodle/gallery) is a [monorepo](https://en.wikipedia.org/wiki/Monorepo) and includes the following folders:

| Folder              | Description                                                                          |
| :------------------ | :----------------------------------------------------------------------------------- |
| `.github/`          | Github templates and action workflows                                                |
| `.vscode/`          | VSCode debug launch profiles                                                         |
| `packages/cli`      | Source code for the CLI                                                              |
| `packages/sdk`      | Source code for the generated OpenAPI SDK                                            |
| `docker/`           | Docker compose resources for dev, test, production                                   |
| `design/`           | Screenshots and logos for the README                                                 |
| `docs/`             | Source code for the [https://docs.opennoodle.de](https://docs.opennoodle.de) website |
| `machine-learning/` | Source code for the `gallery-ml` docker image                                        |
| `gallery-android/`  | Source code for the native Android app (Kotlin)                                      |
| `gallery-ios/`      | Source code for the native iPhone and iPad app (Swift)                               |
| `mobile/`           | Source code for the previous Flutter app, deprecated                                 |
| `native/`           | Immich's Rust core, used by the server and the Flutter app                           |
| `server/`           | Source code for the `gallery-server` docker image                                    |
| `web/`              | Source code for the `web`                                                            |
