# A Mac as runner for the iOS workflows

GitHub's hosted `xcode-27` runners are often all taken: a job then waits 15 minutes and is cancelled. While a maintainer's
Mac is online, "Gallery iOS", "Gallery iOS backup kills" and the iOS half of "Release Gallery Native Mobile" run on it
(label `gallery-mac`); otherwise they run on `xcode-27` as before.

- `heartbeat.sh` runs on the Mac every two minutes and writes the time to the repository variable `MAC_RUNNER_SEEN` while
  GitHub reports the runner online. A workflow's own token may not list runners, hence the variable.
- `.github/workflows/gallery-pick-mac-runner.yml` takes the Mac when that time is under five minutes old and the run is
  trusted, else the hosted runner.
- `job-started.sh` runs on the Mac before each job and refuses anything but those three workflows, started by an account in
  `TRUSTED_ACTORS`, from a branch of this repository. The jobs run as the Mac's own user, so this check is what keeps other
  people's code off it. A pull request cannot change it: the installed copy is outside the checkout.

The release signs with the "Apple Distribution" certificate in the Mac's login keychain, so the Mac needs one; the hosted
runner imports it from the repository's secrets into a keychain of its own.

Install or update (needs Xcode 27 and `gh` signed in as a repository admin): `deployment/mac-runner/install.sh`. To trust
more accounts, run it with `TRUSTED_ACTORS="one two"` and set the repository variable `MAC_RUNNER_ACTORS` to the same list.

In `~/actions-runner-gallery`:

- pause: `./svc.sh stop` (new runs go to the hosted runner after at most five minutes), resume: `./svc.sh start`
- what ran and what was refused: `guard/jobs.log`; heartbeat errors: `guard/heartbeat.log`
- remove: `./svc.sh stop && ./svc.sh uninstall`,
  `launchctl bootout gui/$UID/de.opennoodle.gallery-runner-heartbeat`, delete that plist in `~/Library/LaunchAgents`, then
  `./config.sh remove --token "$(gh api -X POST repos/open-noodle/gallery/actions/runners/remove-token --jq .token)"`

The Mac runs one job at a time and the rest wait for it. It does not idle-sleep during a job, but closing the lid stops
it: a job already given to it then waits or fails. Cancel the run and re-run all jobs to choose a runner again.
