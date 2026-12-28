# Contributing to Noodle Gallery

We appreciate every contribution, and we're happy about every new contributor. So please feel invited to help make Noodle Gallery better!

## Getting started

The [setup guide](https://docs.opennoodle.de/developer/setup) walks you through the dev environment. If you prefer, you can also use [Devcontainers](https://docs.opennoodle.de/developer/devcontainers). The [developer documentation](https://docs.opennoodle.de/developer/architecture) covers the architecture, database migrations, the use of OpenAPI and more.

## General

Please keep pull requests focused. A PR should do exactly one thing and not bleed into other, unrelated areas. The smaller a PR, the fewer changes are likely needed, and the quicker it will likely be merged. For larger or more impactful PRs, please talk to us on [Discord](https://discord.gg/cxBfbuxyG4) first to discuss your plans.

When opening a PR, fill out the template: what you built, why, and how you tested it.

## Finding work

If you are looking for something to work on, browse the open [issues](https://github.com/open-noodle/gallery/issues) and [discussions](https://github.com/open-noodle/gallery/discussions), or ask on Discord. Tell us before you start on a feature, so that two people don't end up building the same thing.

### Opening new issues

If you find bugs or other problems while working on something, please open an issue if there is no open one for the problem yet, and fill out the whole issue template. Feature requests go in [Discussions](https://github.com/open-noodle/gallery/discussions/new?category=ideas).

## Use of Generative AI

We encourage the use of LLMs and AI coding tools. Some projects ban AI-generated code; our experience is that these tools pay off when the person driving them has a clear spec.

**All PRs must include a spec or design document** that describes _what_ the change does and _why_. That holds whether you wrote every line by hand, pair-programmed with an LLM, or handed the job to an agent. With a spec in front of them, reviewers can judge intent and correctness, which is what matters regardless of who (or what) wrote the code.

**All PRs must also include tests.** The spec says _what_ the code should do; the tests show that it does. No tests, no merge.

The "large amount of back-and-forth" that some projects blame on LLM-generated code is, in our experience, a symptom of missing specs and unclear requirements. Solve that, add tests, and it stops mattering which tool wrote the code.

## Community support

If you like helping others, answering questions in GitHub Discussions and on our Discord is always appreciated.
