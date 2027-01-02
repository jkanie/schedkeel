# schedkeel

[![CI](https://github.com/jkanie/schedkeel/actions/workflows/ci.yml/badge.svg)](https://github.com/jkanie/schedkeel/actions/workflows/ci.yml)

A distributed job scheduler on Spring Boot 4. You define jobs with a cron expression and a time zone. schedkeel queues a run when each job is due, then executes it on 1 of any number of server instances. It retries failures with back-off and keeps every run, plus every change to a job. An Angular dashboard and a terminal client sit on top of the same REST API.

![The jobs page of the dashboard](docs/images/dashboard-jobs.png)

## What it does

- Runs 6 kinds of job: HTTP calls, Kafka messages, RabbitMQ messages, Apache Pulsar messages, Spring Batch jobs, log lines (for smoke tests). A RabbitMQ job waits for the broker's confirm and fails when its message reaches no queue. A Pulsar job waits until the broker has stored its message.
- Reads 6-field cron expressions (seconds first) in any time zone, so `0 30 2 * * *` in `America/Toronto` fires at 2:30 local time all year. A fire time that a daylight-saving change removes is skipped.
- Queues 1 run after an outage, not 1 run per missed slot.
- Retries a failed run up to 10 times. The wait doubles after each failure, from a base you choose, up to 1 hour.
- Stops a run that takes longer than its timeout and marks it `TIMED_OUT`.
- Recovers runs from an instance that stopped mid-run: a run still `RUNNING` a minute past its timeout fails, then gets its next attempt when the job has retries left.
- Lets a job forbid overlap: while a run is still queued or running, the next fire is recorded as `SKIPPED`.
- Scales out: every instance claims runs from 1 PostgreSQL queue with `FOR UPDATE SKIP LOCKED`, so no run is taken twice. A Redis lease picks 1 instance to turn cron schedules into runs.
- Starts runs from outside the schedule: a button, an API call, the CLI, a message on a Kafka topic, a message on a RabbitMQ queue.
- Announces every finished run on a Kafka topic as JSON. The event goes through Spring Modulith's publication log in the database, which sends again any event left unsent at a restart.
- Keeps every version of every job (who changed what, when) with Hibernate Envers.
- Archives old runs to CSV files and deletes them from the database with a Spring Batch job, which you schedule like any other job.
- Exposes run durations by job and outcome, plus the queue length, to Prometheus.

## Who it is for

Teams that run cron jobs on several servers today and want 1 place to see what ran, what failed, who changed a schedule. It is also a working reference for 17 Spring projects in 1 code base, each doing a real job, with tests against real PostgreSQL, Redis, Kafka.

## Spring projects in use

| Spring project | Where | What it does here |
|---|---|---|
| Spring Boot 4.1.4 | everywhere | Auto-configuration, Actuator health probes, Testcontainers service connections |
| Spring Framework 7.0.12 | `scheduling`, `run`, `execution` | `CronExpression` for schedules, `JdbcClient` for the queue SQL, `RestClient` for HTTP jobs |
| Spring Data JPA | `job` | Job definitions, with created-by and changed-by auditing |
| Spring Data Envers | `job` | Every version of a job, with the user who made it |
| Spring Data JDBC | `run` | Run history as a simple aggregate, with paging |
| Spring Data Redis | `scheduling` | The leader lease (`SET NX` with an expiry, renewed by a Lua script) |
| Spring Security 7.1.4 | `security` | Form sign-in for the dashboard, HTTP Basic for scripts, the VIEWER role, the ADMIN role, CSRF tokens for the browser, a Content-Security-Policy header |
| Spring Session 4.1.2 | `security` | Dashboard sessions in Redis, so any instance can serve any user |
| Spring Modulith 2.1.2 | all modules | Module boundaries checked by a test, module diagrams, the event publication log |
| Spring Batch 6.0.7 | `housekeeping` | The `archiveRuns` job: a chunk step to CSV, then a delete step |
| Spring for Apache Kafka 4.1.4 | `trigger`, `notify`, `execution` | Trigger topic listener, run-events publisher, Kafka jobs |
| Spring AMQP 4.1.4 | `trigger`, `execution` | Trigger queue listener, RabbitMQ jobs with publisher confirms and returns |
| Spring for Apache Pulsar 2.0.8 | `execution` | Pulsar jobs through `PulsarTemplate`, keyed by the job name (Pulsar client 4.2.5) |
| Spring HATEOAS 3.1.4 | `job`, `run`, `web` | HAL responses with links such as `pause`, `resume`, `trigger` |
| Spring REST Docs 4.0.3 | tests | API documentation built from the integration tests |
| Spring Shell 4.0.3 | `cli` | The `schedkeel` terminal client |
| Micrometer 1.17.4 | `execution` | `schedkeel.run.duration` timer and `schedkeel.runs.queued` gauge for Prometheus |

[ROADMAP.md](ROADMAP.md) plans 26 more steps, each bringing in another Spring project, from Spring Integration to Spring Initializr.

## How it fits together

```
        dashboard (Angular)      schedkeel CLI (Spring Shell)     Kafka and RabbitMQ: schedkeel.triggers
                 \                        |                                  |
                  +------ REST API (HAL, problem details) ------+            |
                                          |                                  v
   +------------------------------- server (Spring Modulith) ----------------------------------+
   |  job: definitions + history     scheduling: cron -> queued run (leader only)               |
   |  run: queue + history           execution: claim, run, time out, retry, metrics            |
   |  security: sign-in, roles       trigger: Kafka or RabbitMQ -> queued run                   |
   |  housekeeping: archiveRuns batch job     notify: run -> Kafka     web: API root, dashboard |
   +--------------------------------------------------------------------------------------------+
          |                          |                          |                          |
     PostgreSQL                    Redis                      Kafka                    RabbitMQ          Pulsar
  jobs, history, runs,        leader lease,           triggers, run events,      triggers,         PULSAR jobs
  batch metadata, event log   sessions                KAFKA jobs                 AMQP jobs
```

Each top-level package under `server/src/main/java/io/github/jkanie/schedkeel` is a Spring Modulith module. `ModularityTests` fails the build when a module reaches into another module's internals, and writes PlantUML diagrams to `server/build/spring-modulith-docs`.

## Built with

- Java 21 (CI also runs on Java 25), Gradle 9.8.2 with the Kotlin DSL and a version catalogue.
- PostgreSQL 17, Redis 8, Apache Kafka 4.1, RabbitMQ 4.1, Apache Pulsar 4.2.5 (Docker images for local work and for tests).
- Hibernate 7.4.18 with Envers, Flyway 12.4.0 migrations.
- Angular 22.3 (stand-alone components, signals, no zone.js), TypeScript 6.0.
- Tests: JUnit 5, AssertJ, Testcontainers 2.0.5, Spring Modulith test support, Vitest 5.1 for the dashboard.
- Format checks: Spotless with palantir-java-format for Java, Prettier for the dashboard.

## Set-up

You need Java 21 or newer, Docker, Node.js 22 (for the dashboard).

Start PostgreSQL, Redis, Kafka, RabbitMQ, Pulsar:

```sh
docker compose up -d
```

Set the 2 sign-in passwords (the server refuses to start without them), then build and run the server with the dashboard inside:

```sh
export SCHEDKEEL_ADMIN_PASSWORD='choose-one'
export SCHEDKEEL_VIEWER_PASSWORD='choose-another'
./gradlew :server:bootJar -PwithDashboard
java -jar server/build/libs/server-0.1.0-SNAPSHOT.jar
```

Open http://localhost:8080 and sign in as `admin` or `viewer`.

To work on the dashboard with live reload, keep the server running and start the Angular dev server, which forwards `/api` to port 8080:

```sh
cd dashboard
npm ci
npm start
```

Then open http://localhost:4200.

### Settings

| Environment variable | Default | Meaning |
|---|---|---|
| `SCHEDKEEL_ADMIN_PASSWORD` | none (required) | Password of the `admin` user (may change jobs) |
| `SCHEDKEEL_VIEWER_PASSWORD` | none (required) | Password of the `viewer` user (may only read) |
| `SCHEDKEEL_DB_URL` | `jdbc:postgresql://localhost:5432/schedkeel` | PostgreSQL |
| `SCHEDKEEL_DB_USER`, `SCHEDKEEL_DB_PASSWORD` | `schedkeel`, `schedkeel` | Matches `compose.yaml`, for local work only |
| `SCHEDKEEL_REDIS_URL` | `redis://localhost:6379` | Redis |
| `SCHEDKEEL_KAFKA_SERVERS` | `localhost:9092` | Kafka bootstrap servers |
| `SCHEDKEEL_RABBITMQ_ADDRESSES` | `localhost:5672` | RabbitMQ host and port |
| `SCHEDKEEL_RABBITMQ_USER`, `SCHEDKEEL_RABBITMQ_PASSWORD` | `guest`, `guest` | The default user of the `rabbitmq` Docker image in `compose.yaml`, for local work only |
| `SCHEDKEEL_PULSAR_URL` | `pulsar://localhost:6650` | Pulsar broker for `PULSAR` jobs. The server starts without a broker, and only a `PULSAR` run needs one. |

Other settings live under `schedkeel.*` in `server/src/main/resources/application.yml`. For example, `schedkeel.execution.http.allowed-hosts` limits which hosts HTTP jobs may call, and `schedkeel.archive.retention-days` (default 30) sets how long finished runs stay in the database. A run keeps the first 4,000 characters of its output (`schedkeel.execution.max-output`). An HTTP job reads only that much of the response body, at 4 bytes a character, so a URL that sends a large or endless body does not fill the memory.

## Use

### Dashboard

- **Jobs**: every job with its schedule and state. Admins also get the New job, Run now, Pause, Resume buttons.
- **A job's page**: its settings, its last 20 runs (click a run for its output), its full change history.
- **Runs**: every run, newest first, with a status filter. The page refreshes every 5 seconds.

![A job's page with a failed run opened](docs/images/dashboard-job.png)

### CLI

Build it with `./gradlew :cli:bootJar`. Each call runs 1 command and exits, so it works in scripts. With no command, it prints help.

```sh
export SCHEDKEEL_URL=http://localhost:8080 SCHEDKEEL_USER=admin SCHEDKEEL_PASSWORD='choose-one'
alias schedkeel='java -jar cli/build/libs/cli-0.1.0-SNAPSHOT.jar'

schedkeel create --name health-check --cron "0 * * * * *" --type HTTP --target http://localhost:8080/actuator/health --retries 2
schedkeel create --name archive-runs --cron "0 0 3 * * *" --zone America/Whitehorse --type BATCH --target archiveRuns --description "Archives finished runs older than 30 days"
schedkeel trigger health-check
schedkeel jobs
schedkeel runs --job health-check --limit 5
schedkeel history health-check
```

```
NAME          CRON         ZONE                TYPE   ENABLED  TARGET
archive-runs  0 0 3 * * *  America/Whitehorse  BATCH  true     archiveRuns
health-check  0 * * * * *  UTC                 HTTP   true     http://localhost:8080/actuator/health
```

`schedkeel jobs --type http` lists only the jobs of that type, in any case. When no job has it, it says so (`No HTTP jobs.`). `schedkeel jobs --name archive` lists only the jobs whose name holds that text, in any case, and works with `--type` too (`No HTTP jobs with "archive" in the name.` when none does). `schedkeel jobs --paused` lists only the paused jobs, such as to find the ones to `resume`, and works with `--type` and `--name` (`No paused HTTP jobs.` when none is paused).

`schedkeel types` counts the jobs of each type, A to Z, with how many of them are paused, then an `ALL` row when there is more than 1 type, such as to see at a glance what a server runs:

```
TYPE   JOBS  PAUSED
BATCH  2     1
HTTP   3     1
ALL    5     2
```

`schedkeel jobs --csv`, `schedkeel runs --csv`, `schedkeel history NAME --csv` print the same rows as CSV, such as to open them in a spreadsheet: a comma between cells, and a cell that holds a comma, a quote, a line break goes in quotes, as RFC 4180 has it. A cell that starts with `=`, `+`, `-`, `@`, a tab, a line break or the full-width form of 1 of them gets a `'` in front, as OWASP's [CSV injection](https://community.owasp.org/attacks/CSV_Injection) page advises, because the target of a LOG, Kafka or batch job is free text. A spreadsheet then shows such a target as text instead of running it as a formula. A missing value, such as the finish time of a run that is still going, is an empty cell. The filters of each command still apply. When no row is left, only the header line is printed, such that a script still sees the columns.

`schedkeel runs --limit N` lists the N newest runs (20 when it is left out), N from 1 to 2000, the page sizes the server takes as asked. `--status failed` keeps 1 status, in any case: QUEUED, RUNNING, SUCCEEDED, FAILED, TIMED_OUT, SKIPPED. Any other value gets an error that lists them, before any call to the server.

Other commands: `job NAME`, `run ID` (1 run with its output, such as the error of a failed run), `pause NAME`, `resume NAME`, `delete NAME`. `run ID --output-only` prints only the run's output, with no field names, such as to search it with `grep`. A run with no output yet prints nothing. A run's output is the body that its target sent back, so `run ID`, `job NAME` and the tables show each control character other than a line break or a tab (such as ESC, which starts a terminal escape sequence, or a carriage return) and each bidi formatting character (such as U+202E) as `\uHHHH`. A target cannot then clear or recolour your terminal or overwrite a line. `--output-only` and `--csv` keep the text as stored, for pipes and spreadsheets. The tables pad each column by the terminal columns its text takes, as glibc's `wcwidth` counts them, so a job name in Chinese, Japanese or Korean, an emoji, an accent typed as a combining mark keep the next column in line.

`schedkeel trigger health-check --wait 60` queues a run, looks at it once a second for up to 60 seconds, then prints the finished run as `run ID` does (status, times, output). A run that is still queued or running at the limit is named with its status and its ID. The wait follows that 1 run, not the re-tries that a failed run may queue.

`schedkeel update health-check --cron "0 */5 * * * *" --retries 0` reads the job, changes only the options given (`--cron`, `--zone`, `--target`, `--payload`, `--retries`, `--description`), then sends the whole job back with `PUT /api/jobs/{name}`. Every other field keeps its value, the job's on or off state among them. The change shows in `history NAME` like 1 made on the dashboard.

`schedkeel next health-check --count 3` lists the next 3 fire times of the job (5 by default, up to 100), worked out from now with the job's cron in its own time zone, the way the server reads them. Each line shows the zone's offset, so a fire that a clock change moves shows where it lands. A paused job gets a line that says none of them fires until `resume NAME`. `--in UTC` (or any other zone) shows the same fire times in that zone instead, while the cron still runs in the job's own zone.

`schedkeel export health-check > health-check.json` prints the job as JSON, with only the 12 fields that the API takes to create a job (no times, no links). `schedkeel import health-check.json` creates a job from such a file, such as a copy on another server, or a new job after its name is changed in the file. A job that already has that name gets the server's error, and nothing changes. `--name NAME` creates it under another name without editing the file, and `--paused` creates it paused whatever the file says, such as `schedkeel import health-check.json --name health-check-eu --paused` to check a copy before it runs. The file may be UTF-8 or UTF-16, with or without a byte order mark, so the file that Windows PowerShell 5.1 writes with `>` (UTF-16LE with a mark) imports as it is.

`schedkeel copy health-check health-check-eu` creates a new job with every field of `health-check` but its name, on the same server, in 1 step. The copy starts paused, such that 2 jobs never do the same work by accident: change it with `update`, then start it with `resume health-check-eu`. A name that is taken gets the server's error, and nothing changes.

### API

Start at `GET /api` and follow the links. `./gradlew :server:asciidoctor` writes the API guide, with every example taken from a test run, to `server/build/docs/asciidoc/index.html`. CI keeps the same file as the `api-docs` artifact of each run.

```sh
curl -u admin:choose-one -H 'Content-Type: application/json' http://localhost:8080/api/jobs -d '{
  "name": "nightly-report", "cron": "0 0 2 * * *", "timeZone": "Europe/Paris",
  "type": "HTTP", "target": "https://reports.example.org/build", "maxRetries": 2 }'
```

Errors come back as problem details (`application/problem+json`), for example `{"status": 400, "detail": "'0 2 * * *' is not a valid cron expression. Use 6 fields: ..."}`. PostgreSQL text cannot hold a NUL character (U+0000), so a NUL in a job's description, target or payload, or in the `job` filter of `GET /api/runs`, gets 400 too.

### Kafka, RabbitMQ, Pulsar

- Send a job name to the Kafka topic `schedkeel.triggers` to queue a run of that job.
- Or send it to the RabbitMQ queue `schedkeel.triggers` (the server declares the queue at start-up). The run's trigger is then `AMQP`.
- An `AMQP` job publishes its payload to the target `exchange/routing-key`, for example `billing/invoice.due`. An empty exchange (`/orders`) is RabbitMQ's default exchange, which routes to the queue named by the key. The run fails when the broker refuses the message (an exchange that does not exist) or returns it (no queue bound to that key), because a dropped message would otherwise look like success.
- A `PULSAR` job sends its payload to the target topic, with the job name as the message key and the properties `x-schedkeel-job` and `x-schedkeel-run`. The target takes 3 forms: a short name (`orders` means `persistent://public/default/orders`), `tenant/namespace/topic` (a persistent topic there), a full `persistent://` or `non-persistent://` name (used as it is). The run waits up to the job's timeout for the broker to store the message, and fails when the broker refuses it, as for a tenant that does not exist.
- Read `schedkeel.run-events` for every finished run, keyed by job name: `{"runId":7,"jobId":2,"jobName":"health-check","status":"SUCCEEDED","trigger":"SCHEDULE","attempt":1,...}`.

### Metrics

`GET /actuator/prometheus` (ADMIN only) includes `schedkeel_run_duration_seconds` by job and status, plus `schedkeel_runs_queued`.

## Tests

```sh
./gradlew build                  # Java: format check, compile with warnings as errors, 136 tests
cd dashboard && npm test         # dashboard: 29 tests
```

A CI job also follows this README: it runs the 1st 2 blocks of [Set-up](#set-up) as written (docker compose, then the server with the dashboard), waits for the health check to say UP, builds the CLI, runs the 1st block of [CLI](#cli), then fails unless `schedkeel jobs` prints the table shown under it. `scripts/readme_check.py` reads the blocks from this file, such that a README step that stops working fails CI.

Besides pushes and pull requests, GitHub Actions runs the CI work-flow every Monday at 09:53 UTC. A break that comes from a new release of a tool, a package, the runner image then shows within a week, with no push needed.

The server's integration tests start PostgreSQL 17, Redis 8, Kafka 4.1, RabbitMQ 4.1, Pulsar 4.2.5 in Docker through Testcontainers, once per test run. A test clock stands still until a test moves it, so schedule tests do not wait for real time. Among them:

- 8 workers claim 200 queued runs at the same time, and no run is claimed twice.
- 2 runs left `RUNNING` by a stopped instance fail 1 minute past their timeout, not sooner, and each gets 1 retry.
- An outage of 45 minutes on an every-minute job queues 1 run.
- A failed HTTP call is retried after its back-off. The wait doubles each time, and retries stop after the last one.
- A job's history shows each change with the user who made it.
- The dashboard's sign-in flow runs as a browser does it: XSRF-TOKEN cookie, X-XSRF-TOKEN header, SESSION cookie in Redis. A POST without the header gets 403.
- Every response carries a Content-Security-Policy header: scripts and every other resource load only from the server, and no site can frame the dashboard. Styles keep `'unsafe-inline'`, because Angular adds `<style>` elements for its component styles while the page runs. The production build of the dashboard has no inline script for the policy to refuse, because it does not inline its critical CSS (`inlineCritical: false` in `dashboard/angular.json`).
- The `archiveRuns` batch job writes old runs to CSV, deletes them, leaves recent runs.
- A message on the trigger topic queues a run. Every finished run reaches the run-events topic.
- A RabbitMQ job's message reaches the bound queue with its payload and headers. A message that reaches no queue fails the run with the broker's `312 NO_ROUTE`, and an exchange that does not exist fails it too. A job name on the RabbitMQ trigger queue queues a run.
- A Pulsar job's message reaches a subscriber with its payload, the job name as key, the job and run properties. A short topic name lands in `public/default`, and a tenant that does not exist fails the run.

## Project layout

```
server/      Spring Boot application (1 Spring Modulith module per package)
cli/         Spring Shell terminal client
dashboard/   Angular dashboard (built into the server jar with -PwithDashboard)
compose.yaml PostgreSQL, Redis, Kafka, RabbitMQ, Pulsar for local work
```

## Licence

MIT. See [LICENSE](LICENSE).
