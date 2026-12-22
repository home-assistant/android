---
# Dispatched by the E2E workflow after every run, passed or failed: the flows only
# prove the screens they walk through, while a missing R8 keep rule can fail
# somewhere else, caught and logged. Why a failed run failed is the job of the
# E2E failure triage, not of this workflow.
on:
  workflow_dispatch:
    inputs:
      run-id:
        description: "Run ID of the E2E run to check"
        required: true
        type: string

# The agent itself never writes. Opening and commenting on issues happens in the
# safe-outputs jobs, which get their own scoped permissions.
permissions:
  contents: read
  actions: read
  issues: read
  copilot-requests: write

# One slot per checked run, so a second dispatch for the same run waits instead
# of racing it on the e2e-r8 issue.
concurrency:
  job-discriminator: ${{ github.event.inputs.run-id }}

engine: copilot

network: defaults

timeout-minutes: 15

tools:
  github:
    toolsets: [issues, repos]
  bash: ["ls", "cat", "head", "tail", "grep", "wc", "find", "jq", "file"]

# Fetched deterministically, like in the E2E failure triage: the agent reads plain
# files far more reliably than it unpacks archives.
pre-agent-steps:
  # Best effort: a run that failed before the build has no artifacts, and the
  # agent then reports nothing.
  - name: Download artifacts of the run
    continue-on-error: true
    uses: actions/download-artifact@9000827ccba6bdab643e8b6fd33ac0654aef8333  # v8.0.2
    with:
      name: e2e-artifacts
      path: e2e-artifacts
      run-id: ${{ github.event.inputs.run-id }}
      github-token: ${{ secrets.GITHUB_TOKEN }}

  - name: Write check context
    env:
      RUN_ID: ${{ github.event.inputs.run-id }}
      RUN_URL: ${{ github.server_url }}/${{ github.repository }}/actions/runs/${{ github.event.inputs.run-id }}
    run: |
      {
        echo "Checked run ID: $RUN_ID"
        echo "Checked run URL: $RUN_URL"
      } > check-context.txt

# Its own label and title, so the E2E workflow, which closes the e2e-failure
# issues on a green night, leaves these to a maintainer.
#
# A run of this workflow that fails, times out, or lacks a tool or data must stay
# silent too: an issue here always means a proven R8 finding.
safe-outputs:
  report-failure-as-issue: false
  report-missing-tool: false
  report-missing-data: false
  report-incomplete: false
  create-issue:
    title-prefix: "Nightly E2E R8 finding: "
    labels: [e2e-r8]
    max: 1
  add-comment:
    target: "*"
    max: 1
---

# E2E R8 check

The nightly `E2E` workflow ran. Whether it passed or failed, check whether the app, which is shrunk and optimized by R8, hit an R8 problem. You are diagnosing only: do not change any file, and do not open a pull request. When the run failed, another workflow triages that failure: do not try to explain it here.

Most nights there is nothing to find. Then call `noop` and stop: no issue, no comment.

## What you have

- `check-context.txt`, holding the ID and URL of the run. Read it first and use that URL in what you report.
- The artifacts of that run, already unpacked in `e2e-artifacts/`. A run that failed early may have no `logcat-api*.txt` or no `r8/` there: then call `noop` saying which is missing, and stop.

## How to check

Read `.agents/skills/ha-android-r8/SKILL.md` and run its sections 1 and 2 on every `e2e-artifacts/logcat-api*.txt`, with `e2e-artifacts/r8/` as the R8 outputs. The logcat files are already retraced.

A hit is a finding only when it passes both tests of that skill: it comes from the app, and `usage.txt` or `resources.txt` shows that R8 removed exactly what the error names, as the skill defines removed. A name that merely appears in those files proves nothing. Without that proof the hit is inconclusive: do not report it.

## Constraints

- The job is killed after 15 minutes, startup included, and a killed run reports nothing. Run `date` first, and finish before 12 minutes have passed.
- The shell accepts only `ls`, `cat`, `head`, `tail`, `grep`, `wc`, `find`, `jq`, `file`, `date`, `echo`, `printf`, `pwd`, `sort`, `uniq`, and `yq`. Anything else is denied, and a denied command stays denied when rephrased. Use `jq` and `grep` with absolute paths.
- `e2e-artifacts/r8/mapping.txt` and `usage.txt` are large: only `grep` them, never `cat` them.
- The workspace and the artifacts are read-only. Write only under `/tmp/gh-aw/`.

## What to report

With no finding, call `noop` with one line saying how many logcat files you checked.

With a finding, search the repository for an open issue labelled `e2e-r8`.

- **If one already describes the same class, member, or resource**, call `noop`: it is known.
- **If one exists for something else**, add a comment to it with the new finding.
- **If none exists**, create one. The title is prefixed for you, so supply only a short description, for example `FooSerializer removed, decoding fails on API 31`.

A finding holds, in this order: what R8 removed and what needed it; the quoted logcat lines with their file name; the quoted `usage.txt` or `resources.txt` lines; the keep rule to add and the file it belongs in, following section 3 of the skill; a link to the run.
