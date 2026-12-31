dev:
	@printf "This command has been removed. Please use:\n\n    mise dev          # or mise //:dev from another directory\n\n" >&2 && exit 1

dev-down:
	@printf "This command has been removed. Please use:\n\n    mise dev-down          # or mise //:dev-down from another directory\n\n" >&2 && exit 1

dev-update:
	@printf "This command has been removed. Please use:\n\n    mise dev-update          # or mise //:dev-update from another directory\n\n" >&2 && exit 1

dev-scale:
	@printf "This command has been removed. Please use:\n\n    mise dev-scale          # or mise //:dev-scale from another directory\n\n" >&2 && exit 1

dev-docs:
	npm --prefix docs run start

.PHONY: e2e
e2e:
	@printf "This command has been removed. Please use:\n\n    mise e2e          # or mise //:e2e from another directory\n\n" >&2 && exit 1

e2e-dev:
	@printf "This command has been removed. Please use:\n\n    mise e2e-dev          # or mise //:e2e-dev from another directory\n\n" >&2 && exit 1

e2e-update:
	@printf "This command has been removed. Please use:\n\n    mise e2e-update          # or mise //:e2e-update from another directory\n\n" >&2 && exit 1

e2e-down:
	@printf "This command has been removed. Please use:\n\n    mise e2e-down          # or mise //:e2e-down from another directory\n\n" >&2 && exit 1

# Run e2e tests against the already-running dev stack (make dev)
e2e-web-dev:
	cd e2e && PLAYWRIGHT_BASE_URL=http://127.0.0.1:2283 PLAYWRIGHT_DB_PORT=5432 PLAYWRIGHT_DISABLE_WEBSERVER=1 pnpm exec playwright test --project=web

e2e-web-dev-ui:
	cd e2e && PLAYWRIGHT_BASE_URL=http://127.0.0.1:2283 PLAYWRIGHT_DB_PORT=5432 PLAYWRIGHT_DISABLE_WEBSERVER=1 pnpm exec playwright test --ui --project=web

e2e-api-dev:
	cd e2e && PLAYWRIGHT_BASE_URL=http://127.0.0.1:2283 PLAYWRIGHT_DB_PORT=5432 PLAYWRIGHT_DISABLE_WEBSERVER=1 pnpm test

e2e-integration-dev:
	cd e2e && PLAYWRIGHT_BASE_URL=http://127.0.0.1:2283 PLAYWRIGHT_DB_PORT=5432 PLAYWRIGHT_DISABLE_WEBSERVER=1 pnpm exec playwright test --project=integration

e2e-integration-dev-ui:
	cd e2e && PLAYWRIGHT_BASE_URL=http://127.0.0.1:2283 PLAYWRIGHT_DB_PORT=5432 PLAYWRIGHT_DISABLE_WEBSERVER=1 pnpm exec playwright test --ui --project=integration

.PHONY: e2e-rebase-smoke
e2e-rebase-smoke:
	pnpm --filter @immich/sdk build
	cd e2e && pnpm exec playwright install chromium --only-shell
	cd e2e && { trap 'docker compose down -v' EXIT; docker compose up -d --build --wait && PLAYWRIGHT_DISABLE_WEBSERVER=true pnpm exec playwright test --project=rebase-smoke; }

.PHONY: storage-migration-tests
storage-migration-tests:
	cd e2e && ./storage-migration.sh --cleanup --verbose

.PHONY: storage-migration-e2e
storage-migration-e2e:
	cd e2e && ./storage-migration.sh --cleanup --verbose

UPSTREAM_PREFLIGHT = pnpm --filter @gallery/upstream-preflight

.PHONY: upstream-preflight
upstream-preflight:
	$(UPSTREAM_PREFLIGHT) run preflight

.PHONY: upstream-rebase-ready
upstream-rebase-ready:
	$(UPSTREAM_PREFLIGHT) run ready

# Merge an Immich release into the current update branch and settle the conflicts that have one right answer:
# `make upstream-merge TARGET=refs/upstream/vX.Y.Z`. Settle the rest, then `make upstream-merge CONTINUE=1`
# checks the types and commits. See docs/docs/developer/upstream-rebase-process.md.
.PHONY: upstream-merge
upstream-merge:
	$(UPSTREAM_PREFLIGHT) run upstream-merge $(if $(CONTINUE),--continue,$(if $(TARGET),--target $(TARGET),))

.PHONY: upstream-batch-plan
upstream-batch-plan:
	$(UPSTREAM_PREFLIGHT) run batch-plan

.PHONY: upstream-next-batch
upstream-next-batch:
	$(UPSTREAM_PREFLIGHT) run next-batch

.PHONY: upstream-rolling-start
upstream-rolling-start:
	$(UPSTREAM_PREFLIGHT) run rolling-start $(if $(ROLLING_RESUME),--resume,)

.PHONY: upstream-rolling-status
upstream-rolling-status:
	$(UPSTREAM_PREFLIGHT) run rolling-status

.PHONY: upstream-sync-fork-main
upstream-sync-fork-main:
	$(UPSTREAM_PREFLIGHT) run sync-fork-main $(if $(ROLLING_CONTINUE),--continue,)

.PHONY: upstream-rolling-final-check
upstream-rolling-final-check:
	$(UPSTREAM_PREFLIGHT) run rolling-final-check

.PHONY: upstream-postrebase-audit
upstream-postrebase-audit:
	$(UPSTREAM_PREFLIGHT) run postrebase-audit $(if $(BATCH),--batch $(BATCH),)

# Review-only PR showing the rolling rebase as a diff against main (the rolling branch's own PR
# re-adds the whole fork). Re-run to refresh it after the rolling branch moves.
.PHONY: upstream-review-pr
upstream-review-pr:
	scripts/upstream-review-pr.sh $(if $(ROLLING),--rolling $(ROLLING),) $(if $(BASE),--base $(BASE),) $(if $(DRY_RUN),--dry-run,)

.PHONY: mobile-drift-rebase-check
mobile-drift-rebase-check:
	$(UPSTREAM_PREFLIGHT) run mobile-drift-check $(if $(BATCH),--batch $(BATCH),)

.PHONY: ci-invariants-check
ci-invariants-check:
	$(UPSTREAM_PREFLIGHT) run ci-invariants-check

.PHONY: commit-autolink-check
# `pnpm run <script> -- --range X` swallows the argument and reports a false OK, so invoke the CLI
# directly. The default range starts at the ownership manifest's upstream ref; override it with:
# make commit-autolink-check RANGE=<upstream-ref>..some-branch
#
# Resolve this repo's highest PR number at run time: anything above it is not ours, so `#N` resolves
# to the upstream repo. Freezing this as a constant makes the check flag our OWN new PRs (it did —
# #1020 was reported as foreign the day it merged), while a constant with headroom misses genuine
# low-numbered foreign refs. Falls back to the source default when gh is unavailable/offline.
commit-autolink-check:
	@ceiling=$$(gh --repo open-noodle/gallery pr list --state all --limit 1 --json number \
	             --jq '.[0].number' 2>/dev/null); \
	if [ -n "$$ceiling" ]; then echo "fork PR ceiling: $$ceiling (resolved)"; \
	else echo "fork PR ceiling: source default (gh unavailable)"; fi; \
	$(UPSTREAM_PREFLIGHT) exec tsx src/index.ts commit-autolink-check \
	  $(if $(RANGE),--range $(RANGE),) $${ceiling:+--fork-pr-ceiling $$ceiling}

.PHONY: fork-patches-check
fork-patches-check:
	$(UPSTREAM_PREFLIGHT) run fork-patches-check

.PHONY: rebase-confidence-check
rebase-confidence-check:
	$(UPSTREAM_PREFLIGHT) run rebase-confidence-check $(if $(BATCH),--batch $(BATCH),)

.PHONY: gallery-branding-check
gallery-branding-check:
	branding/scripts/gallery-branding-check.sh

.PHONY: spec-citation-check
spec-citation-check:
	scripts/spec-citation-check.sh

.PHONY: gallery-ml-smoke
gallery-ml-smoke:
	machine-learning/scripts/gallery-ml-smoke.sh

.PHONY: fork-ownership-coverage-check
fork-ownership-coverage-check:
	git diff --name-only "upstream/$$(awk '$$1 == "upstream_branch:" { print $$2; exit }' docs/fork/ownership.yml)...origin/main" | sort > /tmp/gallery-fork-files.txt
	$(UPSTREAM_PREFLIGHT) run coverage -- /tmp/gallery-fork-files.txt docs/fork/ownership.yml --expected-head "$$(git rev-parse origin/main)"

prod:
	@printf "This command has been removed. Please use:\n\n    mise prod          # or mise //:prod from another directory\n\n" >&2 && exit 1

prod-down:
	@printf "This command has been removed. Please use:\n\n    mise prod-down          # or mise //:prod-down from another directory\n\n" >&2 && exit 1

prod-scale:
	@printf "This command has been removed. Please use:\n\n    mise prod-scale          # or mise //:prod-scale from another directory\n\n" >&2 && exit 1

.PHONY: open-api
open-api:
	@printf "This command has been removed. Please use:\n\n    mise open-api          # or mise //:open-api from another directory\n\n" >&2 && exit 1

sql:
	@printf "This command has been removed. Please use:\n\n    mise sql               # or mise //:sql from another directory\n\n" >&2 && exit 1


renovate:
  LOG_LEVEL=debug pnpm exec renovate --platform=local --repository-cache=reset

# Include .env file if it exists
-include docker/.env

MODULES = e2e server web cli sdk docs .github

test-e2e:
	@printf "This command has been removed. Please use:\n\n    mise //e2e:test               # or mise //e2e:test-web for web tests, respectively\n\n" >&2 && exit 1

clean:
	@printf "This command has been removed. Please use:\n\n    mise clean               # or mise //:clean from another directory\n\n" >&2 && exit 1
