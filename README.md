# OdoBot 
Odobot is a web task execution system that reduces token use by AI agents for known tasks.

The experiment described in the 'Token Efficient Task Execution via Application Behavior Modeling for Web Agents' paper submitted to [CASCON 2026](https://conf.researchr.org/home/cascon-2026), is fully reproducible using this repository. 

The paper's raw results are [available on Zenodo](https://zenodo.org/records/21344539). 

A copy of the paper submission can be found [in this repository](/odobot_cascon_2026.pdf).

## Reproducible Functionalities
- [x] Host a Canvas LMS environment seeded with data to support the execution of 45 agent evaluation tasks.
  
  Details on the evaluation tasks can be found [here](https://github.com/aianta/canvas-evaluation-scripts/blob/main/sample_generated_data/cascon-2026/README.md).

  To run the environment standalone at port 8088 for the evaluation of your own agent use the command: 

  `docker run -d --name canvas-bench -p 8088:80 aianta/canvas-bench:cascon-2026` 

  See instruction for evaluating custom agents [below](#evaluating-custom-agents).


- [x] Recreate the CASCON 2026 experimental results.
  - [x] Execute OdoBot with the [application behavioral model](https://zenodo.org/records/22666468) used to produce the CASCON 2026 paper results on the Canvas LMS environment.
  - [x] Execute Agent-E on the Canvas environment using the 45 tasks used to produce the results in the CASCON 2026 paper.
  - [x] Execute WebVoyager on the Canvas environment using the 45 tasks used to produce the results in the CASCON 2026 paper.


## Work in progress 
The functionality described below is implemented, but not yet matured into documented reusable features, as such they require manual invocation of various sub-components of OdoBot and other auxiliary software artifacts.

A high-level overview of OdoBot's (messy, evolving) internals can be found [here](./docs/odobot-architecture-manifest.md). 

- [ ] Collecting your own trajectories using the OdoX browser extension. 
- [ ] Constructing custom application behavioral models using your own trajectories.
- [ ] Generating new simulated course/assignment/page/quiz/instructor/student/discussion data to create variations of the Canvas evaluation environment.

> [!NOTE]
> Environment setup and experiment runner scripts were created with the help of Claude Code, and human validated. 
> 
>For brevity and clarity, instructions below are human curated, with optional AI generated details hidden in collapsable sections.


# Requirements

To reproduce the CASCON 2026 experiment you need:

* [docker](https://docs.docker.com/engine/install/)
* GIT
* Python 3.9 or newer on `PATH`.
* OpenAI API Key and credits.
* Windows 11 - Environment setup and experiment runner scripts are .bat 
* Multi-core processor and ~16GB of available RAM to run docker containers for the evaluation environment, browser environment, and agent. 

# Installation 


1. Clone this git repository.
2. Open a terminal and set `OPENAI_API_KEY` and `OPENAI_MODEL` environment variables with the desired values.

```
setx OPENAI_API_KEY "sk-***"
setx OPENAI_MODEL "gpt-5.4-mini"
```
3. Run `.\cascon-environment-setup.bat` to download:
    * The [application behavioral model](https://zenodo.org/records/22666468) from Zenodo
    * The docker image for the canvas environment.
    * The docker image for selenium/firefox-standalone (used by OdoBot to interact with Canvas)
    * The docker image for OdoBot itself.
    * The docker image for Agent-E, modified to capture network activity for evaluation.
    * The docker image for WebVoyager, modified to capture network activity for evaluation. 

Additionally, the script also propagates the `OPENAI_API_KEY` and `OPENAI_MODEL` into the correct configuration files/container environment variables for OdoBot, Agent-E, and WebVoyager.   

>[!NOTE]
> If your API key changes, or you want to execute the experiment with a different model, change the environment variables and run `.\cascon-environment-setup.bat` again.

<details>
<summary>AI Generated Details</summary>

The `cascon-environment-setup` script does the following:
* Checks out the [`canvas-evaluation-scripts`](https://github.com/aianta/canvas-evaluation-scripts) submodule, which holds `evaluation_script.py` and the `sample_generated_data/cascon-2026` task dataset that all three agents are scored against. `.gitmodules` records an SSH URL, so if the fetch fails the script retries over HTTPS — that only changes your local clone's config, not the committed `.gitmodules`.
* Installs the two Python packages the evaluation script needs: `regex`, which `core.py` imports, and `tzdata`. `tzdata` is easy to overlook — Windows ships no system timezone database, and loading `tasks.json` constructs `ZoneInfo` objects for the Date-Time reference answers, so without it the evaluator raises `ZoneInfoNotFoundError` before scoring anything. It is not listed in the submodule's `requirements.txt` because evaluation had only ever been run on Linux.
* Downloads the application behavioral model constructed from trajectories on Canvas LMS and unpacks it into the `/db` folder. It is archived on Zenodo as [OdoBot CASCON 2026 Application Behavioral Model](https://doi.org/10.5281/zenodo.22666468) (CC-BY-4.0, ~290MB). The download is checked against a known size and MD5 before extraction, since a truncated transfer otherwise surfaces as a confusing zip error. Only OdoBot uses this model — Agent-E and WebVoyager drive Canvas through the browser, so they run without it.
* Downloads the `odobot` [docker image](https://hub.docker.com/r/aianta/odobot).
* Downloads the `canvas-bench` [docker image](https://hub.docker.com/r/aianta/canvas-bench) containing a version of Canvas LMS loaded with the test data required to complete the evaluation tasks used in the CASCON 2026 paper.
* Downloads the [`selenium/standalone-firefox`](https://hub.docker.com/r/selenium/standalone-firefox) docker image, the browser OdoBot drives during experiments. The Dev Edition channel is required because OdoX is installed as an unsigned permanent add-on, and Firefox only honours `xpinstall.signatures.required=false` on Dev Edition, Nightly and ESR builds. The image is pinned by digest (`sha256:a17bbdea…`) rather than to the `:dev` tag, which moves; that digest is Firefox 156.0b3 / geckodriver 0.37.1 / Selenium Grid 4.48.0.
* Copies the example config files inside `/config`, renaming them to drop the `-example` suffix (`taskplanner-example.yaml` -> `taskplanner.yaml`), then sets the OpenAI secret key and model values inside them from `OPENAI_API_KEY` and `OPENAI_MODEL`. The `modelOverride` key in `config/main.yaml` is set to `OPENAI_MODEL` as well, since it takes precedence over the per-service `model` values.
* Writes `agents_llm_config.json` for Agent-E, which reads its model name and API key *only* from that file — never from the environment — and whose entrypoint exits `78` if it is missing. The generated parameters (`temperature: 1`, `seed: 12345`, no `top_p`) match the configuration the CASCON 2026 Agent-E results were produced with, rather than the upstream `agents_llm_config-example.json`, whose `temperature: 0.0` / `top_p: 0.001` current reasoning models reject. The file holds your API key in plaintext and is gitignored.

</details>

# Running Experiments 
An experiment is the exection of all tasks specified in a task file by an agent. 
```
.\cascon-experiment.bat <TASK FILE> <NUM INSTANCES> [--agent NAME] [--logs|--no-logs]
```
* `TASK FILE`: The tasks to run. The format depends on the agent:

  | `--agent` | Full run | Smoke test |
    |---|---|---|
  | `odobot` (default) | `cascon-experiment.json` | `cascon-experiment-smoke-test.json` |
  | `agent-e` | `cascon-experiment-agent-e.json` | `cascon-experiment-agent-e-smoke-test.json` |
  | `webvoyager` | `cascon-experiment-webvoyager.jsonl` | `cascon-experiment-webvoyager-smoke-test.jsonl` |

* `NUM INSTANCES`: The number of times the experiment will be repeated. The environment is reset between instances.
* `--agent NAME`: `odobot` (the default), `odobot-uncharted`, `odobot-hybrid`, `agent-e`, or `webvoyager`. `odobot` is OdoBot's charted mode; `odobot-uncharted` and `odobot-hybrid` run its other [execution modes](#task-execution-modes).
* `--logs` / `--no-logs`: For OdoBot only, captures container logs to a file.
* `--fresh-odobot`: Recreate the `odobot` container, ending anything it is running. By default a running `odobot` container is shared, see below.

<details>
<summary>AI Generated Details</summary>

* `--logs` / `--no-logs`: Whether to capture the agent container's output into `execution_events/<experimentId>-<INSTANCE>/logs/`. On by default. OdoBot is verbose (roughly 500KB for a 3-task run), so `--no-logs` skips it; an instance that fails still gets its log written either way. Set the `ODOBOT_CAPTURE_LOGS` environment variable to `1` or `0` to change the default.

For each instance the script resets the environment, builds a per-instance copy of the task file, runs the agent, and writes an evaluation report. What it starts depends on the agent:

* **OdoBot** needs the Canvas, Selenium Firefox and OdoBot containers. The experiment definition is POSTed to OdoBot's `/api/evaluate` endpoint, and OdoBot evaluates itself using the copy of the evaluation scripts baked into its own image. A `-{INSTANCE}` suffix is appended to the `experimentId` field from the JSON file.
* **OdoBot is shared.** It runs each evaluate request on a task verticle of its own, so one container serves several experiments at once, e.g. this script and a WebArena scheduler run. The reset recreates Canvas and Firefox but leaves a running `odobot` container alone, and reuses it if it runs `ODOBOT_IMAGE`, writes to this checkout's `execution_events`, and was started after the last change to `config\*.yaml` (OdoBot reads its config, including the API key, only when it starts). Otherwise the script stops with the reason. If no `odobot` container is running, it starts one. The captured log covers the experiment's own time window, but lines from other experiments running at the same time are mixed in.
* **Agent-E and WebVoyager** need only the Canvas container — both bundle their own browser — and are launched with `docker run`. Their experiment id is derived from the task file's name, so `cascon-experiment-agent-e.json` produces `cascon-agent-e-1`, `cascon-agent-e-2`, and so on. They are scored after the run by this script, because OdoBot's `/api/evaluate` endpoint only executes OdoBot's own agents (see [Task Execution Modes](#task-execution-modes)) and cannot be handed a baseline run.

>Note: Experiment results appear in `execution_events/{experimentId}-{INSTANCE}`, with the evaluation script's output in its `results` subfolder, for every agent.

>Note: Both baseline task files hardcode `http://localhost:8088` as their start URL and neither agent has a URL override, so the per-instance copy is rewritten to the Canvas container's address on the `odobot-net` bridge. This does not affect scoring — `core.py` keeps only `urlparse(url).path`, so the host and port never reach the matcher.

>Note: A full 45-task baseline run takes hours, and WebVoyager's network dumps can reach ~19MB per task (roughly 1GB per run).


While an OdoBot experiment is running you can watch the browser at `http://localhost:7900` (password: `secret`). The baseline agents run their browsers headless, so there is nothing to watch — follow their log instead.


</details>

## Smoke Test Commands

(2 task instances)

```
 .\cascon-experiment.bat cascon-experiment-smoke-test.json 1
 .\cascon-experiment.bat cascon-experiment-uncharted-smoke-test.json 1 --agent odobot-uncharted
 .\cascon-experiment.bat cascon-experiment-agent-e-smoke-test.json 1 --agent agent-e
 .\cascon-experiment.bat cascon-experiment-webvoyager-smoke-test.jsonl 1 --agent webvoyager
```

## Full Experiment Commands

(45 task instances * 5 instances)

```
 .\cascon-experiment.bat cascon-experiment.json 5
 .\cascon-experiment.bat cascon-experiment-agent-e.json 5 --agent agent-e
 .\cascon-experiment.bat cascon-experiment-webvoyager.jsonl 5 --agent webvoyager
```

## Task Execution Modes

OdoBot executes tasks in one of three modes, chosen with the `agent` query parameter of `POST /api/evaluate`. The parameter also selects which field of each task entry is read.

| `agent=` | Task field | Mode | Agent |
|---|---|---|---|
| `odoBot` (default) | `odoBot` | charted | `ChartedAgent`, tasks predefined in terms of the navigation model |
| `odoBotNL` | `odoBotNL` | charted | `ChartedAgent`, natural language tasks. This is the CASCON 2026 evaluation, and what `cascon-experiment.bat` sends. |
| `uncharted` | `odoBotNL` | uncharted | `Qwen38Agent`, which acts on screenshots of the page |
| `hybrid` | `odoBotNL` | hybrid | Not implemented yet: the agent gives up on its first observation. |

Charted mode runs as it did for the CASCON evaluation, with three deliberate changes: the starting node is localized from the URL of the page OdoX reports when transmission starts; OdoX no longer sends the events it recorded before transmission started; and TinyMCE edits reach the timeline again, with screenshots.

Before each task the browser opens the experiment's `webAppURL`. A task may set `startUrl` to open another page instead, so one experiment can hold tasks of several applications (see `resource-use-sampling.json`). The address must be reachable from the Firefox container. `userLocation` is not opened, because task files often hold host-side addresses there. OdoX captures the network events of the hosts in the experiment's `targetHosts` (e.g. `["http://172.23.0.2", "http://172.23.0.5:8023"]`, or `["*"]` for every host). Without `targetHosts`, it captures the host of the page the task starts on.

Every mode builds the main timeline from OdoX's events. It is saved to `execution_events/<experimentId>/<task>.json` and evaluated the same way in every mode, so charted and uncharted runs are scored alike.

Uncharted mode also builds a second, uncharted observation timeline, which is the only thing the Qwen agent sees. It holds the observation OdoX sends when transmission starts, then one observation per step. After a step is sent, the harness waits until OdoX has sent no event for 1.5 s (15 s at most, and never before a `wait` action ends), then asks OdoX for a screenshot (`UnchartedStepObserver`). OdoX first waits for the page to settle: until no top-frame navigation is pending and no relevant request is in flight for 0.5 s, 30 s at most. A relevant request is one of the observed tab's, to an http(s) URL on the target host (OdoBot's own hosts excluded), of any type but websocket, media, beacon, ping, csp_report and speculative, not yet completed or failed, and under 60 s old. This does not change which requests appear in the charted trajectory. See [the uncharted flow](docs/uncharted-webarena-flow/index.html#settle) and odo-sight's `scripts/pageActivity.js`. These observations never enter the main timeline. Every timer and timeout of a step (dispatch pacing, the `EXECUTE_DONE` limit, both observation waits, the screenshot reply timeout, task limits), and where they overlap, is listed under [Timing knobs](docs/uncharted-webarena-flow/index.html#timing).

<details>
<summary>LLM settings (both modes)</summary>

Both agents talk to an OpenAI-compatible server through one set of client settings: an optional `llm` object in the body of the evaluate request, next to `tasks`. Missing keys take the defaults of OSWorld's `run_multienv_qwen3_8.py`; a key set to `null` is not sent.

```json
{
  "experimentId": "local-llm-smoke-test",
  "evaluationDatasetPath": "sample_generated_data/cascon-2026/tasks.json",
  "llm": {
    "model": "qwen3.8-27b",
    "base_url": "http://host.docker.internal:8080/v1",
    "api_key": "dummy"
  },
  "tasks": [ ... ]
}
```

| Key | Default | |
|---|---|---|
| `model` | `qwen3.8-27b` | Model name sent to the server. |
| `base_url` | `http://127.0.0.1:8080/v1` | Base URL of the server, including `/v1`. `null` (or `https://api.openai.com/v1`) is the OpenAI API. |
| `api_key` | see below | Local servers accept any value. |
| `max_tokens` | `4096` | Completion token limit, sent as `max_completion_tokens` to the OpenAI API and as `max_tokens` to other servers. |
| `temperature`, `top_p` | `1.0`, `0.95` | Sampling. |
| `top_k`, `presence_penalty` | `20`, omitted | Non-standard body fields. |
| `extra_body` | `{}` | Fields merged into the request body as they are, e.g. `{"chat_template_kwargs": {"enable_thinking": false}}`. |
| `timeout_seconds`, `max_attempts` | `130`, `5` | Per request timeout, and attempts per model call. |

- **Uncharted mode** always uses these settings, with the defaults when there is no `llm` object.
- **Charted mode** uses them for every chat completion of the task planner, Snippet2XML and DataEntry2Label services while a task runs, instead of the services' yaml `openAI` settings. Without an `llm` object those yaml settings apply, as before. The similar-task search keeps using OpenAI embeddings (`vectorConfig` in `config/model-construction.yaml`), because the odobot store (`db/odobot.db`, or Postgres with `storage.backend: postgres` in `config/main.yaml`) holds `text-embedding-3-large` vectors, so a charted run needs an OpenAI key even against a local server. Any `<think>` block a server returns inside an answer is removed before the services read it.

To use an OpenAI model, set `base_url` to `null` and omit the settings OpenAI does not accept, as `cascon-experiment.json` and `cascon-experiment-smoke-test.json` do:

```json
"llm": { "model": "gpt-5.6-luna", "base_url": null, "max_tokens": null, "temperature": null, "top_p": null, "top_k": null, "timeout_seconds": 600, "max_attempts": 3 }
```

Without an `api_key`, requests to the OpenAI API use the `secretKey` of each service's yaml `openAI` settings, so task files need not hold the key. Other servers never get that key; without an `api_key` they get `dummy`. `max_tokens: null` sends no limit, since GPT-5 models count their reasoning against it; the timeout and attempts match the client library's defaults, which the yaml settings use.

OdoBot runs in a container, where `127.0.0.1` is the container itself: a model server running on the host is reached at `host.docker.internal`, as in the example above and in `cascon-experiment-local-llm-smoke-test.json` (charted) and `cascon-experiment-uncharted-smoke-test.json` (uncharted).

The Qwen agent's own settings go in an optional `qwen` object:

| Key | Default | |
|---|---|---|
| `history_n` | `5` | Steps replayed as conversation turns. |
| `image_max`, `fold_size` | `5`, `2` | Screenshots kept before older ones are collapsed, and how many are collapsed at a time. |
| `coord` | `relative` | `relative` (a 1000x1000 grid) or `absolute` (resized screenshot pixels). |
| `collapse_text` | `This screenshot has been collapsed.` | Replaces a collapsed screenshot. |

Older task files that put the client keys in `qwen` still work; `llm` takes precedence when both set a key.

Invalid settings are rejected with `400` before anything is launched. `cascon-experiment.bat --agent odobot-uncharted` runs a task file in uncharted mode; it only changes the `agent` query parameter it sends, so the file must hold `odoBotNL` tasks.

The Qwen agent writes `<task>-qwen38-trajectory.jsonl` and `<task>-qwen38-messages-step-<n>.json` next to the task's events.

</details>

<details>
<summary>Token usage</summary>

The harness counts the tokens and LLM calls of every task, whichever agent runs it, broken down by kind (`chat_completion` or `embedding`), by call type (e.g. `path-selection`, `element-pick`, `uncharted-step`) and by agent. Each call type also gets the min, max and mean tokens of a single call.

The same files record wall clock time, under `timing`. A task is timed in phases: `setupMs` (browser and OdoX setup, from `beforeSetup`), `executionMs` (the agent running the task, until it completes, fails or times out), `artifactsMs` (saving its history and events), `scoringMs` (the evaluation script, only when a dataset is given) and `totalMs` (`beforeSetup` to `afterScoring`). Durations are taken from a monotonic clock.

Execution is split into `inferenceMs`, the time at least one LLM call was in flight, and `otherExecutionMs`, everything else: sending instructions to OdoX, waiting for the application to update, instruction delays and the harness's own work. They add up to `executionMs`. A call counts from sending the request until it returns or finally fails, including its retries and, for the uncharted agent, the backoff between them; overlapping calls are counted once, and a call still in flight when the task ends counts up to that point. Each call type also gets `inferenceMs` (the sum of its call durations, so call types can overlap) and `failedCalls`, and the task gets `failedAttempts` (retried attempts).

- `execution_events/<experimentId>/<task>-tokens.json`: the usage of one task. It is written when the task completes, fails or times out, and written again with the remaining phases once the task has been scored.
- `execution_events/<experimentId>/results/<experimentId>-tokens.json`: the experiment summary over every `*-tokens.json` in the experiment folder (so a resumed experiment includes earlier runs):
  - per task min, max, mean and sum of input, output and total tokens and LLM calls
  - per call type and kind: the totals, per call stats and per task stats (tasks without that call type count as 0)
  - under `timing`: min, max, mean and sum of each phase (including `inferenceMs` and `otherExecutionMs`), `inferenceShare` (the fraction of execution spent waiting on inference), the fastest and slowest task by execution time, execution and inference time by outcome (completed or failed), and the experiment's `wallClockMs` and `skippedTasks`. The wall clock runs from the request to the end of the last task. Task files from before timing was recorded count toward tokens only.

Telemetry reports the task totals, LLM calls, phase durations, inference and other execution time and failed LLM attempts, and the experiment totals and per task min, max and mean. Each task's `Duration` is its execution time, and so are the experiment's per task duration stats. The experiment's `Duration` is its wall clock time, and it also reports total and mean task inference time and the inference share.

</details>





# Running Evaluation

Every run is scored by `evaluation_script.py` from the `canvas-evaluation-scripts` submodule, which matches the HTTP requests an agent made against the `answer_key` patterns in `sample_generated_data/cascon-2026/tasks.json`. 

`cascon-experiment.bat` runs it for you and writes the report to `execution_events/<experimentId>/results/<experimentId>-results.json`, then prints the headline numbers:

```
  correct    31
  incorrect  15
  total      45
  %_correct  68.89
```

<details>
<summary>AI Generated Details</summary>

Evaluation is entirely offline: it reads artifacts from disk and needs no access to Canvas.

The three agents produce different artifacts, so the script passes a different flag for each:

| Agent | Artifacts | Evaluation flag |
|---|---|---|
| OdoBot | `execution_events/<experimentId>/*.json` | `--odobot-execution-events` (run inside the OdoBot container) |
| OdoBot, uncharted mode | `execution_events/<experimentId>/*.json` | `--odobot-uncharted-execution-events`: the same evaluation, without the check of the target the charted agent's task query construction chose |
| Agent-E | `<experimentId>/artifacts/logs/test_results_for_<experimentId>/network_logs/` | `--agent-e-network-logs` |
| WebVoyager | `<experimentId>/webvoyager/<timestamp>/` | `--wv-network-logs` |

>**Important:** the evaluator builds its denominator from the artifacts it *finds*, not from the task list. A task that produced no artifact disappears from the calculation rather than scoring as a failure, so a run that died halfway through would report `20/20` instead of `20/45`. `cascon-experiment.bat` counts the artifacts against the task count and warns when they do not match. This matters most for WebVoyager, which catches every exception and exits `0` even when the batch aborted early — its exit code is not a reliable signal.

>Note: Information-Seeking tasks are out of scope; that path is a stub in `evaluation_script.py`. The 45 instances all three agents run are the Side-effect tasks, which are scored from the captured network requests.

To score an existing set of artifacts by hand, run the script from the submodule directory (it does `from core import *`, so the working directory matters):

```
cd canvas-evaluation-scripts
python -X utf8 evaluation_script.py ^
  -t sample_generated_data/cascon-2026/tasks.json ^
  -o results.json ^
  --agent-e-network-logs <path to network_logs>
```

</details>

# Evaluating Custom Agents
To evaluate your own agent against the provided Canvas benchmark you must:

* Instrument your agent to log network requests as it performs a task.
* Save network logs in a file following the naming convention `<task-instance-id>_network_logs.json`
* Put all network log files in a single folder.

Execute the evaluation script with the following command:

`python -X utf8 evaluation_script.py -t canvas-evaluation-scripts/sample_generated_data/cascon-2026/tasks.json -o custom-agent-results.json --agent-e-network-logs /path/to/your/network/logs`

This will output a `custom-agent-results.json` file with your agent's performance on the benchmark.

>[!NOTE] The task instance ids should match those found in `canvas-evaluation-scripts/sample_generated_data/cascon-2026/tasks.json`

Format expected inside `<task-instance-id>_network_logs.json`

```json
{
        "method": "POST",
        "url": "http://172.23.0.2/courses/8/assignments/284/submissions/27",
        "postData": "submission%5Bassignment_id%5D=284&submission%5Bgroup_comment%5D=0&submission%5Buser_id%5D=27&submission%5Bcomment%5D=Thank+you+for+the+feedback!&_method=PUT&authenticity_token=WrsBO2SQUJozH2AX4RGSW0oUolV9BSWy4npxVqcuhgoOj3VtT8QjsURaB3%2FOYsZpE2LzBTpjUNyoHwkR1UzMYA%3D%3D",
        "postDataJson": {
            "submission[assignment_id]": "284",
            "submission[group_comment]": "0",
            "submission[user_id]": "27",
            "submission[comment]": "Thank you for the feedback!",
            "_method": "PUT",
            "authenticity_token": "WrsBO2SQUJozH2AX4RGSW0oUolV9BSWy4npxVqcuhgoOj3VtT8QjsURaB3/OYsZpE2LzBTpjUNyoHwkR1UzMYA=="
        }
    }
```

<details>
<summary>AI Generated Details for network event format</summary>

`method` &rarr;  HTTP verb, compared verbatim against ground truth ("GET", "POST", "PUT", "DELETE") 

`url` &rarr;  Full URL. Parsed with urlparse; path and query are rejoined as path?query to match the ground-truth api_path

`postDataJson` &rarr;  Already-parsed body. Must be an object — a list is coerced to {}; a scalar (string/number) raises RuntimeError: request_body must be a dict

`postData` &rarr; Raw body string. Only consulted when postDataJson is absent or null. Tried as JSON first; on failure falls back to parse_qs, which yields `{"key": ["value"]}`

</details>



>[!WARNING]
> End of CASCON 2026 experiment reproduction instructions.


# Development 

Documentation below is for development work on OdoBot.


## Trajectory dataset

With `"saveTrajectories": true` in an evaluate request, OdoBot saves every task's trajectory to a shareable dataset in `db/`:

* `db/trajectories.db`: one row per task run, with the task as received (session cookies removed), the WebArena scorer's result (`eval_result`, `score`, `success`) and the full evaluation report. It also holds:
  * the top-level entities of both timelines (charted clicks, data entries, effects, network events, and the uncharted observations), with their metadata and deduplicated, readable page snapshots
  * every uncharted step, with the model's full reasoning, the action, the provider and token counts
  * links from each step to the charted entities it caused (`seq_window`, `spatial`)

  The `interaction_thoughts` view gives the reasoning behind each interaction.
* `db/screenshots/<experimentId>/<stem>/`: viewport screenshots, element crops and action crops, referenced from the database by paths relative to `db/`.

The task field `requireFullReasoning` (uncharted agent) fails a task whose model reasoning doesn't come back in full, instead of saving it without.

Tasks stage their trajectory in `db/staging/` before reporting their outcome, and a single writer commits them, so a crash loses nothing that was staged. Don't open the live database from Windows during a run; read a copy made by `POST /api/trajectories/snapshot`. `GET /api/trajectories/status` shows the commit backlog. `POST /api/trajectories/import` commits leftover staging, and `POST /api/trajectories/vacuum` compacts the database between runs.

The schema, the linking methods, example queries and the OpenRouter reasoning setup are in [docs/capturing-trajectories-at-scale](./docs/capturing-trajectories-at-scale/index.html) (a local file, since `*.html` is not committed).

The schema is at version 3: `trajectories.notes` and `timeline_entities.notes` hold what a person wrote in the Trajectory Debugger (agent runs leave them NULL). OdoBot migrates a version 2 database in place when it opens it; an older OdoBot then refuses it.

## Trajectory Debugger

Record a trajectory by hand and watch the charted timeline OdoBot builds from it, live, e.g. to find out why some pages log no clicks. `POST /api/debug/record` (port 8076) opens Firefox on the grid with OdoX, logs in to the task's sites, opens the start page and starts OdoX's transmission, with no agent. Only once OdoX confirms does it answer, with the noVNC link to drive the browser and the debugger's link:

```
curl -X POST http://localhost:8076/api/debug/record -H 'content-type: application/json' -d '{
  "startUrl": "http://172.23.11.1/admin/admin/dashboard/",
  "odoSightPath": "./odo-sight.xpi",
  "guidanceServiceHost": "172.23.0.2:7080",
  "firefoxDockerGridURL": "http://172.23.0.20:4444",
  "targetHosts": ["*"],
  "viewerUrl": "http://localhost:7900/?autoconnect=1&resize=scale&password=secret"
}'
```

The body takes the evaluate request's browser fields, plus a `startUrl` and/or one `task` whose `environment` names the sites and session login, as a WebArena scheduler request does (`startUrl` wins). One session runs at a time; `DELETE /api/debug/record/<sessionId>` ends it (the browser closes, the timelines stay) and `GET /api/debug/record` shows it.

The debugger (`http://localhost:8077`, `config/trajectory-debugger.yaml`, workspace in `db/debugger/`) shows timelines one above the other, aligned by position and colour-coded by kind; click an entity for everything saved for it (row, screenshot with its element outlined, crop, page snapshot) and to annotate it. You can start and stop recording (OdoX's transmission), create, rename, delete and annotate timelines, choose which one recorded events go to (the active one; the first event creates one if none is), cut a timeline after an entity, import timelines from OdoBot's dataset or an uploaded `.zip`/`.db` (as copies: the source is never changed), and download timelines as a zip laid out like `db/`: a `trajectories.db` of this schema (one `trajectories` row per timeline, `execution_mode = HUMAN`, its entities as charted `timeline_entities` rows with their notes, and their page snapshots), the screenshots under `screenshots/<experimentId>/<timelineId>/`, and `timelines.json`. The **OdoX diagnostics** tab shows the event pipeline hop by hop (page scripts → content script → background → OdoBot): the socket, each injected script (injected, loaded, ran), whether LogUI runs and its events reach OdoBot, events dropped for another LogUI session, page errors, and per page whether it went deaf after loading.


## Building Docker Image 

The image packages the shadow jar built on the host (`build/libs/odo-bot-<version>-all.jar`); it doesn't compile OdoBot itself. Build the jar first, and again after every code change, or the image gets the old one:

```
./gradlew shadowJar
docker build --progress=plain -t aianta/odobot -f docker-gradle/Dockerfile .
```

Building needs JDK 26 on the host, the image's Java version. `build/libs/` must hold exactly one `*-all.jar`; after a version change run `./gradlew clean shadowJar`. The build context leaves out the sources, the rest of `build/` and other large folders (see `.dockerignore`).

### Running OdoBot via Docker Compose

OdoBot keeps its relational data (the odobot store, the synthetic-task vectors and the trajectory store) in the backend that `storage.backend` in `config/main.yaml` names: `sqlite` (files under `db/`, no setup) or `postgres` (one server, which any number of OdoBots can share). With `postgres`, OdoBot needs the server at startup and stops if it can't reach it; it does not fall back to SQLite.

`docker-compose.yml` defines both containers: `odobot-postgres` (Postgres 19 with pgvector, built from `docker/postgres/`) and `odobot` (the `aianta/odobot:latest` image, built as above). Compose starts OdoBot only once Postgres reports healthy.

```
docker network create --subnet 172.23.0.0/16 odobot-net    # once, if no other tool has created it
docker compose up -d                                       # Postgres, then OdoBot
docker compose up -d --force-recreate odobot               # recreate OdoBot after rebuilding its image; Postgres keeps running
docker compose up -d postgres                              # Postgres only
docker compose down                                        # remove both containers; the data volume is kept
```

* **Network:** both containers join the external `odobot-net` network, which they share with the Firefox grids, the web applications and the WebArena scheduler. OdoBot is at `172.23.0.2` and Postgres at `172.23.250.10`.
* **Postgres:** reachable as `odobot-postgres:5432` from containers on `odobot-net` and as `localhost:5432` from the host. The user is `postgres`, the password `odobot` (set `ODOBOT_PG_PASSWORD` to change it) and the database `odobot`. The data lives in the `odobot-pg` volume. On a new volume the image creates the `odobot` database and the `vector` extension (`docker/postgres/init-odobot.sql`).
* **Host tools** such as `gradlew trajectorySnapshot` and the Postgres storage tests reach the server at `localhost` (set `ODOBOT_PG_HOST=localhost`). OdoBot doesn't have to be running for them.
* **Name conflicts:** `cascon-experiment.bat` starts its own `odobot` container with `docker run`. If Compose reports that the name `odobot` is already in use, remove that container with `docker rm -f odobot` and run Compose again.

To run OdoBot without Postgres, set `storage.backend: sqlite` and start the `odobot` container alone with the `docker run` line below.

### Running OdoBot via Docker


### Volume Mounts
* `/config`: contains configuration YAML files for OdoBot services
* `/execution_events`: When OdoBot executes tasks on a web application, this folder is populated with logs, telemetry and experiment results.
* `/libs`: External libraries and tools required for OdoBot to function. 
* `/db`: The folder containing SQLite (`odobot.db`, with `storage.backend: sqlite`) and Embedded Neo4J data. These store the application model OdoBot will use during task execution. It also holds the trajectory dataset (`trajectories.db`, `screenshots/`, `staging/`), see [Trajectory dataset](#trajectory-dataset). 

### Port Bindings
* `8076`: This is the port on which OdoBot exposes its `/api/evaluate` endpoint where tasks can be sent for evaluation.
* `7080`: This is the port on which OdoBot exposes its guidance service
* `8077`: The Trajectory Debugger, the web app for recording trajectories by hand, see [Trajectory Debugger](#trajectory-debugger)

```
docker run -p 8076:8076 -p 7080:7080 -p 8077:8077 -v ./config:/application/config -v ./execution_events:/application/execution_events -v ./libs:/application/libs -v ./db:/application/db  --name odobot aianta/odobot
```

## Manual container setup

`cascon-experiment.bat` starts all of these containers for you, and resets Canvas and Firefox for each instance. A running `odobot` container is shared rather than reset (see `--fresh-odobot`). The commands below are here for debugging a run, or for inspecting the environment on its own.

### Environment setup

**Resetting the environment**

`docker rm -f canvas && docker run -d --name canvas -p 8088:80 aianta/canvas-bench:cascon-2026`

**Starting the browser grid**

`docker rm -f selenium-firefox && docker run -d --name selenium-firefox --shm-size=2g -e MOZ_REMOTE_ALLOW_SYSTEM_ACCESS=1 -p 4444:4444 -p 7900:7900 selenium/standalone-firefox@sha256:a17bbdea03f99f61d3ecf8f7b425a8e6dd7fb22dc1926bea454780fc3719cec2`

`MOZ_REMOTE_ALLOW_SYSTEM_ACCESS=1` is required. Since Firefox 152, WebDriver refuses to navigate to any URL outside the `blob`/`file`/`http`/`https` schemes, and refuses to evaluate scripts against privileged browsing contexts. OdoBot needs both in order to configure OdoX through its `moz-extension://` options and bot control pages; without the variable, setup fails with `Navigation to "moz-extension://[...]/options/options.html" is not allowed in this context`.

The variable cannot be supplied from the OdoBot side — geckodriver rejects both the `--remote-allow-system-access` argument and the environment variable itself when they arrive via capabilities — so it has to be set on the container (or, for a local non-containerised driver, in OdoBot's own environment).

The container's noVNC view is on port 7900 if you want to watch a run.