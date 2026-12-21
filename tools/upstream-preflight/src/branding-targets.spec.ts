import fs from 'node:fs';
import path from 'node:path';
import { describe, expect, it } from 'vitest';

// Repo-invariant guard for Slice 12 (findings M6, M8, LOW#20, LOW#21, LOW#22).
//
// `branding/apply-branding.sh` rewrites upstream Immich references to the fork
// brand at Docker-build time by sed'ing specific files. When upstream renames or
// moves one of those files during a rebase, the sed's target string silently
// stops matching and that file ships UNBRANDED (leaks Immich). Neither the build
// nor CI fails, because the branding pass is best-effort per file.
//
// This guard makes that failure loud: for every load-bearing branding target it
// asserts BOTH
//   (a) apply-branding.sh still references the current path, and
//   (b) that path exists in the tree.
// So it fails the NEXT rebase if upstream renames the file again (existence
// check) or if the branding target reverts to a stale path (reference check).
// It also pins config.json's upstream base version.

const REPO_ROOT = path.resolve(process.cwd(), '../..');
const APPLY_BRANDING = fs.readFileSync(
  path.join(REPO_ROOT, 'branding/scripts/apply-branding.sh'),
  'utf8',
);
const CONFIG = JSON.parse(
  fs.readFileSync(path.join(REPO_ROOT, 'branding/config.json'), 'utf8'),
);

// Each target's current, correct repo-relative path. apply-branding.sh must
// reference it and it must exist on disk.
const TARGETS: { finding: string; path: string }[] = [
  // M6 — sidebar server-status component renamed server-status.svelte -> ServerStatus.svelte
  {
    finding: 'M6',
    path: 'web/src/lib/components/shared-components/side-bar/ServerStatus.svelte',
  },
  // LOW#22 — ErrorLayout.svelte moved to web/src/routes/
  { finding: 'LOW#22', path: 'web/src/routes/ErrorLayout.svelte' },
  // LOW#20 — cli/ moved to packages/cli, open-api/typescript-sdk/ moved to packages/sdk
  { finding: 'LOW#20', path: 'packages/cli/package.json' },
  { finding: 'LOW#20', path: 'packages/sdk/package.json' },
  // LOW#21 — iOS bundle-id patch target (existence invariant)
  { finding: 'LOW#21', path: 'mobile/ios/Runner.xcodeproj/project.pbxproj' },
];

describe('branding target paths', () => {
  for (const { finding, path: rel } of TARGETS) {
    it(`${finding}: apply-branding.sh references an existing ${rel}`, () => {
      expect(
        fs.existsSync(path.join(REPO_ROOT, rel)),
        `${rel} is missing from the tree`,
      ).toBe(true);
      expect(
        APPLY_BRANDING.includes(rel),
        `apply-branding.sh does not reference ${rel}`,
      ).toBe(true);
    });
  }

  // M8 — the branch is rebased onto upstream Immich v4.0.1, so
  // `branding/config.json` upstream.version is bumped to match. The
  // gallery-revert-to-immich-validation workflow boots the Gallery image
  // against `ghcr.io/immich-app/immich-server:v${upstream.version}`, so this
  // value decides which upstream release the revert script has to land on.
  //
  // A bump normally moves revert-to-immich.sql in the *opposite* direction to a
  // rebase — a migration the tagged release now ships must NOT be reversed and
  // its kysely_migrations row must NOT be deleted — which is why the v3.1.0→v3.2.0
  // bump REMOVED eight entries. This 3.2.0→3.2.2 bump removes none: **v3.2.2 ships
  // byte-identical migrations to v3.2.0** (97 files, `git trees` diff empty), so
  // neither direction of the coverage detector changes. Verified both ways before
  // bumping; do not assume that of the next bump. The 3.2.2→3.2.4 bump likewise
  // removes none: v3.2.3 and v3.2.4 carry no `server/src/schema/` change at all
  // (one mobile fix and a base-image bump, both backported onto `main`). The
  // 3.2.4→3.3.0 bump REMOVES four: ConvertUserOAuthIdEmptyStringToNull,
  // RenameGeoNamesCountries, PersonSharing and
  // AddPersonUserTableSharedBySharedWithConstraint all ship in v3.3.0 (100 files,
  // identical to this branch's), so their reversals and kysely_migrations deletes left.
  // The 3.3.0→3.3.1 bump removes none: v3.3.1 carries no `server/src/schema/`
  // change, so neither direction of the coverage detector moves. The 3.3.1→3.3.3
  // bump removes none either: v3.3.2 and v3.3.3 carry no `server/src/schema/` change
  // (a mobile fix, two base-image bumps and a people-query rewrite). The 3.3.3→3.3.5
  // bump removes none: v3.3.4 ships one new migration (AddAssetFaceAssetState), but
  // this branch carried it only from this very cycle, so revert-to-immich.sql never
  // had an entry for it and the tagged release now owns it. The 3.4.2→4.0.0 bump removes
  // thirteen: every post-tag upstream migration this branch carried ships in v4.0.0. The 4.0.0→4.0.1 bump removes none.
  //
  // Keep this pinned to the base Immich version.
  it('M8: config.json upstream.version is 4.0.1 (base is immich v4.0.1)', () => {
    expect(CONFIG.upstream.version).toBe('4.0.1');
  });
});
