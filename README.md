<p align="center">
  <br/>
  <a href="https://opensource.org/license/agpl-v3"><img src="https://img.shields.io/badge/License-AGPL_v3-blue.svg?color=3F51B5&style=for-the-badge&label=License&logoColor=000000&labelColor=ececec" alt="License: AGPLv3"></a>
  <a href="https://discord.gg/cxBfbuxyG4">
    <img src="https://img.shields.io/discord/1480633426376921239.svg?label=Discord&logo=Discord&style=for-the-badge&logoColor=000000&labelColor=ececec" alt="Discord"/>
  </a>
  <br/>
  <br/>
</p>

<p align="center">
  <a href="#">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="design/gallery-logo-stacked-dark.svg">
      <img src="design/gallery-logo-stacked-light.svg" width="390" alt="Noodle Gallery logo" title="Noodle Gallery Logo">
    </picture>
  </a>
</p>
<h3 align="center">Your photos, on your own server, in an app you will enjoy using</h3>
<h4 align="center">
  <a href="https://opennoodle.de/install">Install in 5 minutes</a>
  ·
  <a href="https://demo.opennoodle.de">Try the live demo</a>
</h4>
<br/>

<p align="center">
  <a href="https://demo.opennoodle.de">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="design/gallery-screenshot.webp">
      <img src="design/gallery-screenshot-light.webp" width="100%" alt="The Noodle Gallery photo timeline in the browser, with trip and birthday memories across the top, next to the same library in the native iOS and Android apps">
    </picture>
  </a>
</p>

> [!NOTE]
> This is a community fork of [Immich](https://github.com/immich-app/immich) with extra features on top. It is currently based on Immich v4.0.1, and we rebase onto new upstream releases as they land. Both share the same foundations, and [this comparison](https://opennoodle.de/noodle-gallery-vs-immich) shows what Gallery adds.

## Want to host your own photos without giving up a great app?

Google Photos and iCloud are hard to leave because they are good. The app is fast, it knows who is in every picture, and your family already uses it. In return, your memories live on someone else's servers, on someone else's terms, for a monthly fee.

Noodle Gallery is an open source [Google Photos alternative](https://opennoodle.de/google-photos-alternative/) that you host yourself. It also [replaces iCloud Photos](https://opennoodle.de/icloud-photos-alternative/) for the whole family, whatever phone they use.

Hosting them yourself fixes that, but it often means a worse app, no easy way to share, and a disk that keeps filling up. **Noodle Gallery is for people who want to own their photos and still enjoy looking at them.**

<p align="center">
  <a href="https://opennoodle.de/media/video/noodle-gallery-en.mp4">
    <img src="design/readme/video.webp" width="70%" alt="Watch the Noodle Gallery video (1 minute 32 seconds)">
  </a>
</p>

### "I take photos on my phone. The app has to be good."

So we built two: one in Swift for iPhone and iPad, one in Kotlin for Android. Pinch from whole years down to a single photo, relive a trip, and keep browsing your timeline when the signal drops. New photos back up in the background, and none is marked as done until your server has it.

<p align="center">
  <a href="https://opennoodle.de/features/native-apps">
    <img src="design/readme/apps.webp" width="100%" alt="Five phone screens from the iPhone and Android apps: the library, the Years view, a shared Family and Friends space, the Months view and a trip memory">
  </a>
</p>

<p align="center">
  <a href="https://apps.apple.com/us/app/noodle-gallery/id6761776289"><b>App Store</b></a>
  ·
  <a href="https://play.google.com/store/apps/details?id=de.opennoodle.gallery"><b>Google Play</b></a>
  ·
  <a href="https://opennoodle.de/features/native-apps">More about the apps</a>
</p>

### "I want to find people without tagging thousands of photos."

Gallery groups the faces in your library, and your pets too if you switch that on. Name someone once and find every photo of them, or describe what you remember, like "sunset at the lake", and search for that. The recognition runs on your own hardware, so your photos are not sent to anyone to be analysed.

<p align="center">
  <a href="https://opennoodle.de/features/global-people">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="design/readme/people-dark.webp">
      <img src="design/readme/people-light.webp" width="100%" alt="The People page: a grid of recognised faces with names, including two dogs and a cat">
    </picture>
  </a>
</p>

### "Half of our family photos are on everyone else's phones."

Put them together in a **Shared Space**: one timeline that everyone adds to, with its own people, map, albums and activity feed. You choose who can edit and who can only look. Photos are linked rather than copied, so sharing takes no extra storage and everyone keeps their own library.

<p align="center">
  <a href="https://opennoodle.de/features/shared-spaces">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="design/readme/spaces-dark.webp">
      <img src="design/readme/spaces-light.webp" width="100%" alt="A shared space called Family and Friends, with tabs for photos, people, albums, map, members and activity above a shared timeline">
    </picture>
  </a>
</p>

### "After twenty trips, our albums are one endless list."

Nest them. Inside a Space, folders hold albums and more folders: Europe, then Italy, then that week in Amalfi. Drag things where they belong, and everyone in the Space sees the same tidy structure. Deleting a folder never deletes the albums inside it.

<p align="center">
  <a href="https://opennoodle.de/features/space-album-folders">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="design/readme/folders-dark.webp">
      <img src="design/readme/folders-light.webp" width="100%" alt="Nested album folders in a shared space: inside Europe are folders for Italy, Hungary, Germany and Austria">
    </picture>
  </a>
</p>

### "My library is outgrowing my server."

Then let storage grow somewhere else. Gallery can keep your photos in any **S3-compatible bucket**, whether that is a cloud provider or MinIO in your own rack. What is already on disk keeps working, and a built-in tool moves it across, or back again, when you are ready.

Your [database backups](https://opennoodle.de/features/s3-database-backups) can go to the same bucket, so if the server dies, the record of your albums, people and Spaces does not die with it.

<p align="center">
  <a href="https://opennoodle.de/features/s3-storage">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="design/readme/storage-dark.webp">
      <img src="design/readme/storage-light.webp" width="100%" alt="Diagram: your server keeps existing files on local disk and writes new uploads to an S3 bucket on AWS S3, Cloudflare R2, Backblaze B2, Wasabi or MinIO">
    </picture>
  </a>
</p>

### And there is a lot more

Import your Google Photos Takeout in the browser, trim videos, clear out screenshots automatically, find duplicate videos, and jump anywhere with <kbd>Cmd</kbd>/<kbd>Ctrl</kbd>+<kbd>K</kbd>. Underneath is everything [Immich](https://github.com/immich-app/immich) already does well.

<h4 align="center">
  <a href="https://opennoodle.de/features">See every feature</a>
  ·
  <a href="https://demo.opennoodle.de">Try the live demo</a>
  ·
  <a href="https://opennoodle.de/install">Install in 5 minutes</a>
</h4>

---

## Switching to This Fork

> [!TIP]
> **Already running Immich?** Switching to Gallery is a three-line config change: two image names in your `docker-compose.yml` and `IMMICH_VERSION=v6` in your `.env`. Your library stays where it is. See the [install guide](https://opennoodle.de/install/#migrate-from-immich).
>
> **Not for you?** A one-command [switch-back script](https://docs.opennoodle.de/guides/switch-back-to-immich) cleans up Gallery-specific tables and columns and puts you back on upstream Immich. Your photos and videos never move.

The switch is a small edit to your Docker Compose setup: the image names, and the version variable if you pin one. Your existing database, configuration and media files are fully compatible.

Your Immich must be at v4.0.1 or older (Gallery's current upstream base), and your database image needs VectorChord 0.4 or newer; see the [switch guide](https://docs.opennoodle.de/guides/switch-to-gallery).

### Step 1: Back Up Your Database

> [!IMPORTANT]
> Always back up your database before switching. This allows you to revert to upstream Immich if needed.

```bash
docker exec -t immich_postgres pg_dumpall -c -U postgres | gzip > immich-db-backup-$(date +%Y%m%d).sql.gz
```

### Step 2: Update Your Docker Compose File

Set the version in your `.env` file:

```bash
IMMICH_VERSION=v6
```

Change the image references in your `docker-compose.yml`:

```diff
services:
  immich-server:
-   image: ghcr.io/immich-app/immich-server:${IMMICH_VERSION:-release}
+   image: ghcr.io/open-noodle/gallery-server:${IMMICH_VERSION:-release}

  immich-machine-learning:
-   image: ghcr.io/immich-app/immich-machine-learning:${IMMICH_VERSION:-release}
+   image: ghcr.io/open-noodle/gallery-ml:${IMMICH_VERSION:-release}
```

For NVIDIA GPU acceleration on the ML container, use the `-cuda` tag variant:

```yaml
image: ghcr.io/open-noodle/gallery-ml:${IMMICH_VERSION:-release}-cuda
```

### Step 3: Restart

```bash
docker compose pull
docker compose up -d
```

That's it. To switch back to upstream Immich later, flip the two image names back and either restore your database backup or run the [automated switch-back script](https://docs.opennoodle.de/guides/switch-back-to-immich). The script drops the Gallery-specific tables, columns and migration records (shared spaces, pet detection, classifications, duplicate data) and leaves a plain upstream Immich database behind. Your photos and videos are never touched.

---

<p align="center">
  <a href="readme_i18n/README_ca_ES.md">Català</a>
  <a href="readme_i18n/README_es_ES.md">Español</a>
  <a href="readme_i18n/README_fr_FR.md">Français</a>
  <a href="readme_i18n/README_it_IT.md">Italiano</a>
  <a href="readme_i18n/README_ja_JP.md">日本語</a>
  <a href="readme_i18n/README_ko_KR.md">한국어</a>
  <a href="readme_i18n/README_de_DE.md">Deutsch</a>
  <a href="readme_i18n/README_nl_NL.md">Nederlands</a>
  <a href="readme_i18n/README_tr_TR.md">Türkçe</a>
  <a href="readme_i18n/README_zh_CN.md">简体中文</a>
  <a href="readme_i18n/README_zh_TW.md">正體中文</a>
  <a href="readme_i18n/README_uk_UA.md">Українська</a>
  <a href="readme_i18n/README_ru_RU.md">Русский</a>
  <a href="readme_i18n/README_bg_BG.md">Български</a>
  <a href="readme_i18n/README_pl_PL.md">Polski</a>
  <a href="readme_i18n/README_pt_BR.md">Português Brasileiro</a>
  <a href="readme_i18n/README_sv_SE.md">Svenska</a>
  <a href="readme_i18n/README_ar_JO.md">العربية</a>
  <a href="readme_i18n/README_vi_VN.md">Tiếng Việt</a>
  <a href="readme_i18n/README_th_TH.md">ภาษาไทย</a>
  <a href="readme_i18n/README_ml_IN.md">മലയാളം</a>
</p>

> [!WARNING]
> Always follow [3-2-1](https://www.backblaze.com/blog/the-3-2-1-backup-strategy/) backup plan for your precious photos and videos!

> [!NOTE]
> You can find the full documentation at https://docs.opennoodle.de/.

## Links

- [Website](https://opennoodle.de)
- [Documentation](https://docs.opennoodle.de/)
- [Installation](https://opennoodle.de/install)
- [API Documentation](https://demo.opennoodle.de/doc), an interactive Swagger UI covering every endpoint, fork-specific ones included. Your own instance serves it at `/doc` too
- [Roadmap](https://opennoodle.de/roadmap)
- [Features](https://opennoodle.de/features)

## Translations

Gallery inherits upstream Immich's translations through every rebase. Fork-specific strings are translated in this repo. The [translations guide](https://docs.opennoodle.de/developer/translations) explains how to help.

## Docker Images

Pre-built Docker images are published to GitHub Container Registry (GHCR) under the `open-noodle` organization.

### Available Images

| Image                                   | Description                            |
| :-------------------------------------- | :------------------------------------- |
| `ghcr.io/open-noodle/gallery-server`    | Server + web UI + CLI (all-in-one)     |
| `ghcr.io/open-noodle/gallery-ml`        | Machine learning service (CPU)         |
| `ghcr.io/open-noodle/gallery-ml:*-cuda` | Machine learning service (NVIDIA CUDA) |

### Tags

- `release` / `release-cuda`: the most recent published build, like upstream's `release` tag
- `v6`: floats to the latest v6.x.x release. Set `IMMICH_VERSION=v6` to auto-update within the major version
- `v6.0.0`: a pinned version, using [semantic versioning](https://semver.org/)

## Contributing

Gallery is a community fork and contributions are welcome: bug fixes, features, docs, translations. Come say hi on [Discord](https://discord.gg/cxBfbuxyG4) if you want to talk an idea through first.

### Setting Up a Dev Environment

The repo is a `pnpm` workspace monorepo: server (NestJS), web (SvelteKit), native apps (Swift and Kotlin), the earlier Flutter app, machine-learning (Python), and a few supporting packages. The dev stack runs in Docker Compose, with live reload for the server and the web app.

**Prerequisites:** Docker, Docker Compose, Node.js 22+, and [pnpm](https://pnpm.io/installation).

1. **Fork and clone the repo**

   ```bash
   git clone https://github.com/<your-username>/gallery.git
   cd gallery
   ```

2. **Copy the example env file**

   ```bash
   cp docker/example.env docker/.env
   ```

   The defaults work as they are for local development. Adjust `UPLOAD_LOCATION` and `DB_DATA_LOCATION` if you want to store data somewhere other than the repo directory.

3. **Install dependencies**

   ```bash
   pnpm install
   ```

   This installs deps for every workspace package (server, web, cli, sdk, e2e).

4. **Start the dev stack**

   ```bash
   mise dev
   ```

   This brings up Postgres, Redis, the ML service, the server (with hot reload), and the web UI on http://localhost:2283. The first run downloads ML models and builds containers, so give it a few minutes. Stop it with `mise dev-down`.

### Running Tests and Checks Before You Push

```bash
# Server
cd server && pnpm test          # unit tests
cd server && pnpm check         # TypeScript type check

# Web
cd web && pnpm test             # unit tests
cd web && pnpm check            # svelte-check + tsc

# Translation files, from the repo root
pnpm format                     # prettier --check i18n/
pnpm format:fix                 # prettier --write i18n/
```

CI runs lint, type checks, unit tests and e2e tests on every PR. If you're touching server controllers or repositories, regenerate the OpenAPI clients and SQL query files:

```bash
mise open-api                   # regenerates TS SDK + Dart client
mise sql                        # regenerates SQL query docs (needs DB running)
```

`mise tasks` lists everything else available.

### Opening a Pull Request

- Branch off `main` and keep PRs focused on one change.
- Follow [Conventional Commits](https://www.conventionalcommits.org/) for your commit messages (`feat:`, `fix:`, `docs:`, `chore:`, etc.).
- Fill out the PR template: what you built, why, and how you tested it, plus screenshots or screen recordings for UI work.
- Make sure CI is green before requesting review.

## How Gallery is Built

Gallery is written with a lot of help from AI coding tools (Claude Code and Codex), with humans leading the ideas, the testing and the debugging. We say so openly because it shaped how the project was built.

We would rather be judged on the result. There's a [live demo](https://demo.opennoodle.de) you can click through without installing anything, unit and e2e suites run on every pull request, and the whole thing is open source. Read the code and decide for yourself.

## Acknowledgements

Gallery would not exist without [Immich](https://github.com/immich-app/immich), largely written by hand, and the work of everyone who built it. We rebase onto every upstream release, so the ground Gallery stands on keeps coming from that project.

See [AGENTS.md](AGENTS.md) for a deeper tour of the codebase architecture and common commands.
