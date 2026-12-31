# A Mac as runner for the iOS workflows

GitHub's hosted `xcode-27` runners are often all taken: a job then waits 15 minutes and is cancelled. While a maintainer's
Mac is online, "Gallery iOS", "Gallery iOS backup kills" and the iOS half of "Release Gallery Native Mobile" run on it
(label `gallery-mac`); otherwise they run on `xcode-27` as before.

Every job gets a new virtual machine (macOS 27, Xcode 27) that is deleted after it.

```mermaid
flowchart LR
  pick[gallery-pick-mac-runner.yml] -->|Mac seen in the last 5 minutes| job[job waits for gallery-mac]
  pick -->|else| hosted[xcode-27]
  subgraph Mac
    runner[runner.sh] -->|copy of gallery-base| vm[VM with a one-job runner]
    vm --> softnet
  end
  runner -->|MAC_RUNNER_SEEN| pick
  runner -->|sees the waiting job| job
  vm -->|takes it| job
  softnet -->|public addresses only| internet
```

- `runner.sh` runs on the Mac all the time. It writes the time to the repository variable `MAC_RUNNER_SEEN` every two
  minutes (a workflow's own token may not list runners, hence the variable), and looks for a waiting job every 20 seconds.
- `job-started.sh` runs in the machine before the job's first step and refuses anything but those three workflows, started
  by an account in `TRUSTED_ACTORS`, from a branch of this repository.
- `build-image.sh` makes `gallery-base`, the machine each job's copy is made from. `settings.sh` has the pinned versions and
  the network rules. `check-network.sh` tries from inside a machine to reach the Mac, the router and Tailscale, and fails if
  anything answers; every image build runs it.

## What a job can reach

A job cannot see the Mac's files, keychain, clipboard, `gh` login or other programs: nothing is shared with the machine.
[softnet](https://github.com/openai/softnet) filters its network outside the machine, so root in it cannot change that: no
connection to the Mac, the local network or Tailscale, and no IPv6. What stays possible:

- It can use the internet, from the Mac's address.
- It gets what the workflow gives it. A release gets the store signing secrets, as on a hosted runner; the certificate comes
  from the repository's secrets, not from the Mac.
- A flaw in macOS's virtualization or in softnet would get it out. That is why `job-started.sh` still refuses other people's
  jobs.

## Install or update

In a terminal, with `gh` signed in as a repository admin: `deployment/mac-runner/install.sh`. It downloads 70 GB the first
time and asks for the Mac's password once, for softnet. To trust more accounts, run it with `TRUSTED_ACTORS="one two"` and
set the repository variable `MAC_RUNNER_ACTORS` to the same list.

A new Xcode: put the digest of the new [image](https://github.com/cirruslabs/macos-image-templates) in `settings.sh` and run
it again.

## Operation

In `~/gallery-vm-runner`:

- `./mac-runner.sh off` and `./mac-runner.sh on`; without either it says what the Mac is doing. Off sends new runs to the
  hosted runner at once and stays off after a restart. It does not stop a running job unless you add `--now`.
- what ran: `logs/runner.log`
- remove: turn it off, delete that plist and `~/gallery-vm-runner`, then `sudo rm -r /usr/local/libexec/gallery-runner`

The Mac runs one job at a time and the rest wait for it. It does not idle-sleep during a job, but closing the lid stops
it: a job already given to it then waits or fails. Cancel the run and re-run all jobs to choose a runner again.
