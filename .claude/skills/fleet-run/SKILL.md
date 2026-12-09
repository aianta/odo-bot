---
name: fleet-run
description: Launch, monitor, resume and clean up WebArena experiments on cloud workers with `wasched fleet` - Arbutus VMs created from the worker snapshot (`--pool big|three`), one full repetition per VM, or an existing worker (`--worker URL`). Use when the user asks to run an experiment "in the cloud", "on the fleet", "on Arbutus", "on workers/VMs", with N instances/repetitions per task on remote machines, or to check, resume, pull, or tear down a fleet run.
---

# Fleet runs (`wasched fleet`)

The controller (this machine) creates worker VMs on Arbutus from a volume snapshot, runs the
experiment on them and merges every artifact into the local OdoBot folders and `runs/<run_id>/`.
A local run (`wasched run`) needs none of this; use this skill only for remote execution.

Run commands from the WebArenaScheduler checkout (`C:\Users\aiant\phdspace\odobleja\WebArenaScheduler`;
from an odo-bot session, `cd` there in the shell) with the venv's Python:
`.venv/Scripts/python.exe -m wasched ...` (Windows) or `.venv/bin/python -m wasched ...` (Linux).
Below, `wasched` stands for that. The model, judge and auth settings sent to the workers come from that checkout's
`config/scheduler.yaml` (see the webarena-scheduler skill); its `fleet:` section is documented in
`config/scheduler.example.yaml`.

This skill exists in two places, `WebArenaScheduler/.claude/skills/fleet-run/` and
`odo-bot/.claude/skills/fleet-run/`. Keep them identical: when you change one, copy it to the other.

## How a pool run works (explain this to the user if they ask)

- **One repetition per VM.** Work is split by repetition, never by task. With `--pool three
  --repeats 5`, repetitions 0, 1 and 2 start on three cb12 VMs. Each VM is deleted when its
  repetition is home, and a fresh VM takes repetition 3, then 4.
- **Pools** (in `fleet.pools`): `big` = 1x cb16-60gb-560, `three` = 3x cb12-45gb-420.
- **Shared run id.** Every VM runs the same run id (the OdoBot experimentId). Instance ids are
  `rep*100000 + task`, the ids a local `--repeats` run would use, so files never collide.
- **On failure** (prepare fails, the job fails, the VM is lost, or it's unreachable for
  `fleet.lost_after_s`):
  1. A report goes to `runs/<run_id>/fleet/failures/NN-<vm>.md`.
  2. The VM is deleted.
  3. The repetition continues on a new VM with only the tasks not done yet.
  - It gives up after `fleet.max_attempts` failed VMs, or after 2 VMs in a row make no progress.
- **Action log:** every action is in `runs/<run_id>/fleet/actions.jsonl`.

## 1. Check the environment first

```
wasched fleet status --pool <big|three> [--no-discover]
```
Exit code 0 means ready. Read every ERROR and warn line and fix them, or report them to the user:

| line | what to do |
|---|---|
| `tailscale ... tailscaled is Starting/Stopped/NeedsLogin` | the user starts Tailscale (`tailscale up`) |
| `openstack cloud 'arbutus-fleet' is not in clouds.yaml` | the user must create an Arbutus application credential and add it to clouds.yaml as `arbutus-fleet` (unattended runs must not use the browser login). Do not invent credentials. |
| `not signed in to arbutus` (websso) | the user runs `openstack --os-cloud arbutus token issue` themselves (it opens a browser) |
| `pool ... the quota does not fit` | names the servers holding the cores. **Never shelve, stop or delete a VM the run did not create** (e.g. the template `60GB-WebArenaRunner`): tell the user and let them decide, or suggest `--pool big` |
| `pool ... VM ... belongs to run X, which is not running here` | an orphan: suggest `wasched fleet resume X` or `wasched fleet down X` |
| `image ... local aianta/odobot:... is newer than Docker Hub's` | ask the user whether to push it (`docker push ...`, their Docker Hub account) or run Docker Hub's image (`--use-hub-image`). **Do not push without the user's explicit OK.** |
| `keys OPENROUTER_API_KEY ...: HTTP 401: API key expired` (or no credit left) | an ERROR means odobot's settings use that key: every task would fail with `infra_llm`. The user puts a new key in `~/.openrouter-key` from their own terminal, never through the chat. A warn is a key sent but not used. |
| `postgres ... not reachable` | workers' OdoBot stores trajectories in this machine's Postgres over the tailnet: it must be up |
| `local no worker token` | `WASCHED_FLEET_TOKEN` or `~/.wasched/fleet-token` must hold the token the snapshot's workers accept. Never print it. |

## 2. Make or pick the experiment

Workers have shopping, shopping_admin, reddit, gitlab and wikipedia (no map). Select for those
sites, not this machine's:
```
wasched experiment select --name <name> --available-sites shopping,shopping_admin,reddit,gitlab,wikipedia [--ids ...|--total N ...]
wasched experiment show experiments/<name>.json
```
Repetitions can be set in the experiment (`--repeats N`) or at launch (`fleet run --repeats N`,
which wins).

## 3. Launch

A pool run takes hours and must outlive this conversation's commands. Start it in the background
with its output going to a log file, and give the user the run id:
```
wasched fleet run -e experiments/<name>.json --pool <big|three> --repeats <N> [--run-id <id>] [--use-hub-image]
```
- **Image:** by default the newest tag of `aianta/odobot` on Docker Hub, pinned by digest. Use
  `--odobot-image aianta/odobot:<tag>` to choose one; it must exist on Docker Hub.
- **Prompting:** without a terminal, a newer local-only image stops the run unless `--use-hub-image`
  is passed. Settle the image question with the user (step 1) before launching in the background.
- **Smoke test first** when the snapshot, pool or code changed:
  `--dry-run fake --repeats 2` on a 2-3 task experiment. It uses the fake OdoBot: no LLM, no sites.
- **With a worker the user started:** `--worker http://<tailscale ip>:8090 [--prepare]` instead of
  `--pool`. Never pass both.

Quota is checked before any VM is created. If it fails, nothing was created.

**Worker code** (`fleet.worker_code`, default `latest`):
- At run start the controller picks the newest commit on `origin`, on any branch, and keeps it in `fleet.json` for
  the whole run. Each new VM checks it out at boot (`/usr/local/sbin/wasched-update`, from cloud-init) and restarts
  `wasched serve` on it before it is prepared: the `code_update` and `code_ok` actions.
- So **push worker-side changes before launching**: uncommitted or unpushed code never reaches the VMs.
  `fleet status` shows the commit workers would run (`code` line) and warns when this checkout differs.
- Other settings: `controller` (this checkout's commit, which must be pushed), `off` (the snapshot's code), or a
  branch, tag or commit.
- If a VM never reports the commit, provisioning fails at stage `code`. The VM's console log in the failure report
  has `wasched-update:` lines saying why: fetch, checkout or dependency install.
- Changes under `tools/` (e.g. the systemd unit) still need a new snapshot (`tools/install --worker`, then
  `prepare-snapshot`).

## 4. Monitor

- `wasched fleet status <run_id>` shows each repetition (status, VM, attempt, done/total) and the
  failure reports.
- To follow progress, watch the log or `runs/<run_id>/fleet/actions.jsonl` for these events:
  - `job_start`, `pull`, `job_end`, `rep_done` and `run_end` mark normal progress;
  - `failure`, `failure_report`, `rep_resume`, `rep_failed` and `vm_delete_failed` need a look.
  - Use a filter that matches both kinds (failure lines included).
- When a failure report appears, read it and summarise it for the user: what failed, the end of
  the worker/OdoBot/console logs, and what the controller did next. Debugging leads are in
  `runs/<run_id>/fleet/failures/<vm>/` (console.log, wasched.log, odobot.log, salvage/).

## 5. Interruptions and cleanup

- **Ctrl-C or a killed controller** leaves the VMs running. Then:
  - `wasched fleet resume <run_id>` re-attaches to running jobs and starts the remaining repetitions;
  - `--retry-failed` also retries repetitions that gave up.
- **Delete a run's VMs** with `wasched fleet down <run_id>`. It lists them and asks first; add
  `--yes` only when the user has already confirmed deleting them.
- **After a run, confirm nothing is left:** `wasched fleet status --pool <pool>` shows no orphan
  lines, and `openstack --os-cloud arbutus-fleet volume list` lists no leftover boot volumes.
- **A merge conflict** keeps the VM and marks the repetition `conflict`: a local file differs from
  the worker's, and nothing is ever overwritten. Report it to the user; don't delete local files to
  get past it.

## 6. Results

- `runs/<run_id>/fleet/summary.md` (and `.json`) has, per repetition, status, attempts, tasks done,
  success rate and classes; per task, passes out of N; and totals.
- Per VM: `runs/<run_id>/workers/<vm>/run/` holds the ledger and `report.md`.
- OdoBot artifacts are merged into `fleet.destinations`: by default
  `<odo-bot>/execution_events/<run_id>/` and `<odo-bot>/db/{screenshots,staging}/<run_id>/`.
  `wasched fleet where <run_id>` prints the exact paths.
- Staged, uncommitted trajectories are committed later with OdoBot's `/api/trajectories/import`.
- In a pool run, each VM's OdoBot writes its own experiment summary under the shared run id. They are kept apart
  in `execution_events/<run_id>/results/<vm>/`; the run's totals are in `fleet/summary.md`.

## 7. Learn from finished runs

```
wasched fleet learn [RUN_ID ...] [--dry-run]     # no ids: pick from the 10 latest fleet runs
```
- Folds each run's task durations and resource measurements into per-flavor models under
  `<state_dir>/fleet/<flavor>/` (`durations.json`, `profiles.json`, `learned.json`). Fleet VMs are not this machine,
  so they never touch `state/profiles.json` or `state/durations.json`.
- Each run is folded in once. Durations are refit from every learned run of the flavor; profiles are updated
  incrementally (RAM only grows).
- **Skipped:** fake dry runs, unfinished runs (resume them first), and runs where no task really ran. For durations,
  only tasks of class `ok` or `agent_fail` count, so a run whose LLM key had expired teaches nothing wrong.
- Show the `--dry-run` output to the user before writing when in doubt.
- **Pool runs use them.** At launch, the controller loads the pool flavor's models, pins them in
  `runs/<run_id>/fleet/models.json`, and sends them with every job; each worker's `wasched plan` uses them instead
  of the snapshot's defaults. The same models apply to the whole run (resumes and replacement VMs included), even if
  `fleet learn` runs meanwhile. `fleet.json` (`models`), failure reports and `summary.md` say what a run planned with.
  With nothing learned for a flavor yet, workers keep their defaults.

## Rules

- **Never print or log secrets:** the worker token, OpenStack credentials and API keys.
  `fleet.json`, `actions.jsonl` and the failure reports hold none of them; keep it that way.
- **Never run `openstack` against the websso `arbutus` cloud without a valid cached sign-in.**
  It would open a browser and hang. `wasched fleet status` checks the sign-in safely.
- **Ask before anything that costs allocation or touches what the run didn't create:** larger
  pools, deleting VMs, pushing images.
