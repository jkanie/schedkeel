package io.github.jkanie.schedkeel.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.shell.core.command.annotation.Argument;
import org.springframework.shell.core.command.annotation.Command;
import org.springframework.shell.core.command.annotation.Option;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The shell commands. Each returns the text the shell prints. */
@Component
class JobCommands {

    /** Waits between 2 looks at a run, while trigger --wait follows it. Tests replace it. */
    interface Pause {
        void second();
    }

    private final SchedkeelClient client;
    private Pause pause = JobCommands::sleepOneSecond;
    private Clock clock = Clock.systemUTC();

    JobCommands(SchedkeelClient client) {
        this.client = client;
    }

    void pause(Pause pause) {
        this.pause = pause;
    }

    void clock(Clock clock) {
        this.clock = clock;
    }

    /** The names of the server's RunStatus enum, in its order. */
    static final List<String> RUN_STATUSES =
            List.of("QUEUED", "RUNNING", "SUCCEEDED", "FAILED", "TIMED_OUT", "SKIPPED");

    private static final DateTimeFormatter FIRE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx (EEE)", Locale.ROOT);

    @Command(name = "next", group = "Jobs", description = "Show the next fire times of a job")
    String next(
            @Argument(index = 0, description = "Job name") String name,
            @Option(longName = "count", defaultValue = "5", description = "How many, 1 to 100") int count,
            @Option(longName = "in", description = "Show the times in this zone, such as UTC") String in) {
        if (count < 1 || count > 100) {
            return "Error: --count must be from 1 to 100.";
        }
        ZoneId shownIn;
        try {
            shownIn = in == null ? null : ZoneId.of(in);
        } catch (DateTimeException e) {
            return "Error: --in needs a time zone such as America/Whitehorse or UTC, got '" + in + "'.";
        }
        return call(() -> {
            JsonNode job = client.job(name);
            String cron = text(job, "cron");
            String zone = text(job, "timeZone");
            CronExpression expression;
            ZoneId zoneId;
            try {
                expression = CronExpression.parse(cron);
                zoneId = ZoneId.of(zone);
            } catch (IllegalArgumentException | DateTimeException e) {
                return "Error: the job's cron or zone cannot be read here: " + e.getMessage();
            }
            // The cron runs in the job's zone, --in changes only how each time is shown.
            String shown = shownIn == null ? "" : ", shown in " + shownIn.getId();
            StringBuilder out = new StringBuilder("Next fires of " + name + " (" + cron + ", " + zone + shown + "):\n");
            ZonedDateTime at = ZonedDateTime.now(clock).withZoneSameInstant(zoneId);
            int fires = 0;
            while (fires < count) {
                at = expression.next(at);
                if (at == null) {
                    break;
                }
                out.append(FIRE.format(shownIn == null ? at : at.withZoneSameInstant(shownIn)))
                        .append('\n');
                fires++;
            }
            if (fires == 0) {
                out.append("None. The cron never fires again.\n");
            }
            if (!job.path("enabled").asBoolean(true)) {
                out.append("The job is paused, so none of these fires until resume NAME.\n");
            }
            return out.toString().stripTrailing();
        });
    }

    @Command(name = "jobs", group = "Jobs", description = "List every job, or only the jobs of 1 type or name")
    String jobs(
            @Option(longName = "type", description = "Only jobs of this type, such as HTTP") String type,
            @Option(longName = "name", description = "Only jobs whose name holds this text, in any case") String name,
            @Option(longName = "paused", description = "Only the paused jobs") boolean paused,
            @Option(longName = "csv", description = "Print CSV, such as for a spreadsheet") boolean csv) {
        return call(() -> {
            Table table = new Table("NAME", "CRON", "ZONE", "TYPE", "ENABLED", "TARGET");
            boolean any = false;
            String part = name == null ? null : name.toLowerCase(Locale.ROOT);
            for (JsonNode job : client.jobs()) {
                any = true;
                if (type != null && !text(job, "type").equalsIgnoreCase(type)) {
                    continue;
                }
                if (part != null && !text(job, "name").toLowerCase(Locale.ROOT).contains(part)) {
                    continue;
                }
                if (paused && job.path("enabled").asBoolean(true)) {
                    continue;
                }
                table.row(
                        cell(job, "name"),
                        cell(job, "cron"),
                        cell(job, "timeZone"),
                        cell(job, "type"),
                        cell(job, "enabled"),
                        cell(job, "target"));
            }
            if (csv) {
                return table.csv();
            }
            if (!any) {
                return table.render(
                        "No jobs yet. Create one with: create --name ... --cron ... --type ... --target ...");
            }
            String kind = (paused ? "paused " : "") + (type == null ? "" : type.toUpperCase(Locale.ROOT) + " ");
            return table.render(
                    name == null ? "No " + kind + "jobs." : "No " + kind + "jobs with \"" + name + "\" in the name.");
        });
    }

    @Command(name = "types", group = "Jobs", description = "Count the jobs of each type, with how many are paused")
    String types() {
        return call(() -> {
            // Type name -> {jobs, paused}, A to Z by type, then 1 ALL row when there is more than 1 type.
            Map<String, int[]> counts = new TreeMap<>();
            int[] all = new int[2];
            for (JsonNode job : client.jobs()) {
                int[] count = counts.computeIfAbsent(text(job, "type"), t -> new int[2]);
                boolean paused = !job.path("enabled").asBoolean(true);
                for (int[] c : List.of(count, all)) {
                    c[0]++;
                    c[1] += paused ? 1 : 0;
                }
            }
            Table table = new Table("TYPE", "JOBS", "PAUSED");
            counts.forEach((type, c) -> table.row(type, String.valueOf(c[0]), String.valueOf(c[1])));
            if (counts.size() > 1) {
                table.row("ALL", String.valueOf(all[0]), String.valueOf(all[1]));
            }
            return table.render("No jobs yet. Create one with: create --name ... --cron ... --type ... --target ...");
        });
    }

    @Command(name = "job", group = "Jobs", description = "Show 1 job")
    String job(@Argument(index = 0, description = "Job name") String name) {
        return call(() -> describe(client.job(name)));
    }

    @Command(name = "create", group = "Jobs", description = "Create a job")
    String create(
            @Option(longName = "name", required = true, description = "Unique job name") String name,
            @Option(longName = "cron", required = true, description = "6-field cron, in quotes") String cron,
            @Option(longName = "type", required = true, description = "LOG, HTTP, KAFKA, AMQP, PULSAR, BATCH")
                    String type,
            @Option(longName = "target", required = true, description = "URL, topic or batch job name") String target,
            @Option(longName = "zone", description = "Time zone, for example America/Whitehorse") String zone,
            @Option(longName = "payload", description = "Body, message or log text") String payload,
            @Option(longName = "retries", description = "Retries after a failed first attempt") Integer retries,
            @Option(longName = "description", description = "What the job is for") String description) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("name", name);
        fields.put("cron", cron);
        fields.put("type", type.toUpperCase(Locale.ROOT));
        fields.put("target", target);
        putIfSet(fields, "timeZone", zone);
        putIfSet(fields, "payload", payload);
        putIfSet(fields, "maxRetries", retries);
        putIfSet(fields, "description", description);
        return call(() -> "Created.\n" + describe(client.create(fields)));
    }

    /** The fields of a job that PUT /api/jobs/{name} takes. update copies them from the job as it is. */
    static final List<String> REQUEST_FIELDS = List.of(
            "name",
            "description",
            "cron",
            "timeZone",
            "type",
            "target",
            "payload",
            "enabled",
            "concurrency",
            "maxRetries",
            "retryBackoffSeconds",
            "timeoutSeconds");

    @Command(name = "update", group = "Jobs", description = "Change some fields of a job, keep the rest")
    String update(
            @Argument(index = 0, description = "Job name") String name,
            @Option(longName = "cron", description = "6-field cron, in quotes") String cron,
            @Option(longName = "zone", description = "Time zone, for example America/Whitehorse") String zone,
            @Option(longName = "target", description = "URL, topic or batch job name") String target,
            @Option(longName = "payload", description = "Body, message or log text") String payload,
            @Option(longName = "retries", description = "Retries after a failed first attempt") Integer retries,
            @Option(longName = "description", description = "What the job is for") String description) {
        Map<String, Object> changes = new LinkedHashMap<>();
        putIfSet(changes, "cron", cron);
        putIfSet(changes, "timeZone", zone);
        putIfSet(changes, "target", target);
        putIfSet(changes, "payload", payload);
        putIfSet(changes, "maxRetries", retries);
        putIfSet(changes, "description", description);
        if (changes.isEmpty()) {
            return "Error: give 1 or more of --cron, --zone, --target, --payload, --retries, --description.";
        }
        return call(() -> {
            Map<String, Object> fields = requestFields(client.job(name));
            fields.putAll(changes);
            return "Updated.\n" + describe(client.update(name, fields));
        });
    }

    /** The fields of job that PUT and POST /api/jobs take, in their order, leaving out nulls. */
    private static Map<String, Object> requestFields(JsonNode job) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String field : REQUEST_FIELDS) {
            JsonNode value = job.path(field);
            if (!value.isMissingNode() && !value.isNull()) {
                fields.put(field, value);
            }
        }
        return fields;
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Command(name = "export", group = "Jobs", description = "Print a job as JSON that import reads")
    String export(@Argument(index = 0, description = "Job name") String name) {
        return call(() -> JSON.writerWithDefaultPrettyPrinter().writeValueAsString(requestFields(client.job(name))));
    }

    @Command(name = "import", group = "Jobs", description = "Create a job from a file that export wrote")
    String importJob(
            @Argument(index = 0, description = "JSON file") String file,
            @Option(longName = "name", description = "Create it under this name instead") String name,
            @Option(longName = "paused", description = "Create it paused, whatever the file says") boolean paused) {
        if (name != null && name.isBlank()) {
            return "Error: --name needs a name, such as: import ping.json --name ping-2";
        }
        JsonNode body;
        try {
            // From bytes, Jackson finds the encoding itself and skips a byte order mark: Windows PowerShell 5.1
            // writes "export ping > ping.json" as UTF-16LE with 1, and a UTF-8 1 stopped readString's text.
            body = JSON.readTree(Files.readAllBytes(Path.of(file)));
        } catch (IOException e) {
            return "Error: cannot read " + file + ": " + e.getMessage();
        } catch (JacksonException e) {
            return "Error: " + file + " is not JSON: " + e.getOriginalMessage();
        }
        if (!body.isObject()) {
            return "Error: " + file + " must hold 1 JSON object, as export writes it.";
        }
        Map<String, Object> fields = requestFields(body);
        if (name != null) {
            fields.put("name", name.strip());
        }
        if (paused) {
            fields.put("enabled", false);
        }
        return call(() -> "Created.\n" + describe(client.create(fields)));
    }

    @Command(name = "copy", group = "Jobs", description = "Create a paused copy of a job under a new name")
    String copy(
            @Argument(index = 0, description = "Job name") String name,
            @Argument(index = 1, description = "Name of the copy") String newName) {
        if (newName == null || newName.isBlank()) {
            return "Error: copy needs the name of the copy, such as: copy " + name + " " + name + "-2";
        }
        if (newName.equals(name)) {
            return "Error: the copy needs a name other than " + name + ".";
        }
        // The copy starts paused, such that 2 jobs never do the same work by accident before the copy is changed.
        return call(() -> {
            Map<String, Object> fields = requestFields(client.job(name));
            fields.put("name", newName);
            fields.put("enabled", false);
            return "Created " + newName + ", paused. Start it with: resume " + newName + "\n"
                    + describe(client.create(fields));
        });
    }

    @Command(name = "trigger", group = "Runs", description = "Run a job now")
    String trigger(
            @Argument(index = 0, description = "Job name") String name,
            @Option(longName = "wait", description = "Wait up to this many seconds for the run to end, then show it")
                    Integer wait) {
        if (wait != null && wait < 1) {
            return "Error: --wait needs 1 or more seconds.";
        }
        return call(() -> {
            JsonNode run = client.trigger(name);
            String queued = "Queued run " + text(run, "id") + " of " + name + ".";
            if (wait == null) {
                return queued;
            }
            long id = run.get("id").asLong();
            String status = text(run, "status");
            for (int second = 0; second < wait; second++) {
                pause.second();
                JsonNode now = client.run(id);
                status = text(now, "status");
                if (!status.equals("QUEUED") && !status.equals("RUNNING")) {
                    return queued + "\n" + describeRun(now);
                }
            }
            return queued + "\nStill " + status + " after " + wait + " seconds. Run: schedkeel run " + id;
        });
    }

    private static void sleepOneSecond() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the run", e);
        }
    }

    @Command(name = "pause", group = "Jobs", description = "Stop a job's schedule")
    String pause(@Argument(index = 0, description = "Job name") String name) {
        return call(() -> {
            client.pause(name);
            return "Paused " + name + ".";
        });
    }

    @Command(name = "resume", group = "Jobs", description = "Start a job's schedule again")
    String resume(@Argument(index = 0, description = "Job name") String name) {
        return call(() -> {
            client.resume(name);
            return "Resumed " + name + ".";
        });
    }

    @Command(name = "delete", group = "Jobs", description = "Delete a job (its runs stay)")
    String delete(@Argument(index = 0, description = "Job name") String name) {
        return call(() -> {
            client.delete(name);
            return "Deleted " + name + ".";
        });
    }

    @Command(name = "runs", group = "Runs", description = "List recent runs, newest first")
    String runs(
            @Option(longName = "job", description = "Only runs of this job") String job,
            @Option(longName = "status", description = "Only runs with this status") String status,
            @Option(longName = "limit", defaultValue = "20", description = "How many, from 1 to 2000") int limit,
            @Option(longName = "csv", description = "Print CSV, such as for a spreadsheet") boolean csv) {
        // The server reads a page size below 1 as its default of 20 and cuts one above 2000 down to 2000, so the
        // CLI says so instead of listing a different number of runs than was asked for.
        if (limit < 1 || limit > 2000) {
            return "Error: --limit must be from 1 to 2000.";
        }
        // The server's RunStatus names are upper case, so the CLI sends the value trimmed and in upper case.
        String wanted =
                status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !RUN_STATUSES.contains(wanted)) {
            return "Error: --status must be 1 of " + String.join(", ", RUN_STATUSES) + ", got '" + status + "'.";
        }
        return call(() -> {
            Table table = new Table("ID", "JOB", "STATUS", "TRIGGER", "ATTEMPT", "SCHEDULED", "FINISHED");
            for (JsonNode run : client.runs(job, wanted, limit)) {
                table.row(
                        cell(run, "id"),
                        cell(run, "jobName"),
                        cell(run, "status"),
                        cell(run, "trigger"),
                        cell(run, "attempt"),
                        cell(run, "scheduledFor"),
                        cell(run, "finishedAt"));
            }
            return csv ? table.csv() : table.render("No runs match.");
        });
    }

    @Command(name = "run", group = "Runs", description = "Show 1 run with its output")
    String run(
            @Argument(index = 0, description = "Run ID") long id,
            @Option(longName = "output-only", description = "Print only the run's output, such as for grep")
                    boolean outputOnly) {
        // With --output-only, a run with no output yet (queued or running) prints nothing, so a pipe gets no "-".
        return call(() -> {
            JsonNode run = client.run(id);
            if (!outputOnly) {
                return describeRun(run);
            }
            JsonNode output = run.path("output");
            return output.isMissingNode() || output.isNull()
                    ? ""
                    : output.asString().stripTrailing();
        });
    }

    @Command(name = "history", group = "Jobs", description = "Show every saved version of a job")
    String history(
            @Argument(index = 0, description = "Job name") String name,
            @Option(longName = "csv", description = "Print CSV, such as for a spreadsheet") boolean csv) {
        return call(() -> {
            Table table = new Table("REV", "CHANGE", "WHEN", "WHO", "CRON", "ENABLED");
            List<JsonNode> revisions = client.history(name);
            for (JsonNode rev : revisions) {
                table.row(
                        cell(rev, "revision"),
                        cell(rev, "change"),
                        cell(rev, "changedAt"),
                        cell(rev, "changedBy"),
                        cell(rev.path("job"), "cron"),
                        cell(rev.path("job"), "enabled"));
            }
            return csv ? table.csv() : table.render("No history.");
        });
    }

    static String describe(JsonNode job) {
        StringBuilder out = new StringBuilder();
        for (String field : List.of(
                "name",
                "description",
                "cron",
                "timeZone",
                "type",
                "target",
                "enabled",
                "concurrency",
                "maxRetries",
                "retryBackoffSeconds",
                "timeoutSeconds",
                "updatedAt",
                "updatedBy")) {
            out.append(String.format("%-20s %s%n", field, TerminalText.shown(text(job, field))));
        }
        return out.toString().stripTrailing();
    }

    /** The fields of a run, 1 per line, then its output (an error message for a failed run) below them. */
    static String describeRun(JsonNode run) {
        StringBuilder out = new StringBuilder();
        for (String field : List.of(
                "id",
                "jobName",
                "status",
                "trigger",
                "attempt",
                "scheduledFor",
                "notBefore",
                "startedAt",
                "finishedAt",
                "owner")) {
            out.append(String.format("%-20s %s%n", field, TerminalText.shown(text(run, field))));
        }
        String output = TerminalText.shown(text(run, "output"));
        if (output.contains("\n")) {
            out.append("output\n").append(output.stripTrailing());
        } else {
            out.append(String.format("%-20s %s", "output", output));
        }
        return out.toString().stripTrailing();
    }

    /** A table cell: the field's text, or null when it is missing or null, which the table shows as "-". */
    private static String cell(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "-" : value.asString();
    }

    private static void putIfSet(Map<String, Object> fields, String key, Object value) {
        if (value != null && !(value instanceof String s && s.isBlank())) {
            fields.put(key, value);
        }
    }

    /** Turns API errors into 1 readable line instead of a stack trace. */
    private static String call(Supplier<String> action) {
        try {
            return action.get();
        } catch (RestClientResponseException e) {
            String detail = "";
            try {
                JsonNode problem = e.getResponseBodyAs(JsonNode.class);
                if (problem != null && problem.hasNonNull("detail")) {
                    detail = ": " + problem.get("detail").asString();
                }
            } catch (RuntimeException ignored) {
                // The body was not a problem detail; the status line is enough.
            }
            return "Error " + e.getStatusCode().value() + detail;
        } catch (ResourceAccessException e) {
            return "Cannot reach the server. Check SCHEDKEEL_URL and that the server is running.";
        }
    }
}
