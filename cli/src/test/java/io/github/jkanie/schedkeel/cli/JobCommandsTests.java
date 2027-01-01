package io.github.jkanie.schedkeel.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class JobCommandsTests {

    private static final MediaType HAL = MediaType.parseMediaType("application/hal+json");

    private MockRestServiceServer server;
    private JobCommands commands;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        commands = new JobCommands(
                new SchedkeelClient(builder, new CliProperties(URI.create("http://sk.test"), "admin", "secret")));
    }

    @AfterEach
    void verify() {
        server.verify();
    }

    @Test
    void listsJobsAsATable() {
        server.expect(requestTo("http://sk.test/api/jobs"))
                .andExpect(header("Authorization", "Basic YWRtaW46c2VjcmV0"))
                .andRespond(withSuccess("""
                        {"_embedded": {"jobs": [
                          {"name": "nightly-report", "cron": "0 0 2 * * *", "timeZone": "UTC",
                           "type": "HTTP", "enabled": true, "target": "https://example.org"}]}}
                        """, HAL));

        assertThat(commands.jobs(null, null, false, false)).isEqualTo("""
                NAME            CRON         ZONE  TYPE  ENABLED  TARGET
                nightly-report  0 0 2 * * *  UTC   HTTP  true     https://example.org""");
    }

    @Test
    void listsOnlyTheJobsOfATypeInAnyCase() {
        String twoJobs = """
                {"_embedded": {"jobs": [
                  {"name": "archive-runs", "cron": "0 0 3 * * *", "timeZone": "UTC",
                   "type": "BATCH", "enabled": true, "target": "archiveRuns"},
                  {"name": "health-check", "cron": "0 * * * * *", "timeZone": "UTC",
                   "type": "HTTP", "enabled": false, "target": "http://localhost:8080/actuator/health"}]}}
                """;
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess(twoJobs, HAL));
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess(twoJobs, HAL));

        assertThat(commands.jobs("http", null, false, false)).isEqualTo("""
                NAME          CRON         ZONE  TYPE  ENABLED  TARGET
                health-check  0 * * * * *  UTC   HTTP  false    http://localhost:8080/actuator/health""");
        assertThat(commands.jobs("kafka", null, false, false)).isEqualTo("No KAFKA jobs.");
    }

    @Test
    void listsOnlyTheJobsWhoseNameHoldsTheText() {
        String threeJobs = """
                {"_embedded": {"jobs": [
                  {"name": "archive-runs", "cron": "0 0 3 * * *", "timeZone": "UTC",
                   "type": "BATCH", "enabled": true, "target": "archiveRuns"},
                  {"name": "health-check", "cron": "0 * * * * *", "timeZone": "UTC",
                   "type": "HTTP", "enabled": false, "target": "http://localhost:8080/actuator/health"},
                  {"name": "Nightly-Archive", "cron": "0 0 1 * * *", "timeZone": "UTC",
                   "type": "HTTP", "enabled": true, "target": "https://example.org"}]}}
                """;
        for (int i = 0; i < 4; i++) {
            server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess(threeJobs, HAL));
        }

        assertThat(commands.jobs(null, "ARCHIVE", false, false)).isEqualTo("""
                NAME             CRON         ZONE  TYPE   ENABLED  TARGET
                archive-runs     0 0 3 * * *  UTC   BATCH  true     archiveRuns
                Nightly-Archive  0 0 1 * * *  UTC   HTTP   true     https://example.org""");
        assertThat(commands.jobs("http", "archive", false, false)).isEqualTo("""
                NAME             CRON         ZONE  TYPE  ENABLED  TARGET
                Nightly-Archive  0 0 1 * * *  UTC   HTTP  true     https://example.org""");
        assertThat(commands.jobs(null, "backup", false, false)).isEqualTo("No jobs with \"backup\" in the name.");
        assertThat(commands.jobs("batch", "check", false, false))
                .isEqualTo("No BATCH jobs with \"check\" in the name.");
    }

    @Test
    void listsOnlyThePausedJobs() {
        String threeJobs = """
                {"_embedded": {"jobs": [
                  {"name": "archive-runs", "cron": "0 0 3 * * *", "timeZone": "UTC",
                   "type": "BATCH", "enabled": true, "target": "archiveRuns"},
                  {"name": "health-check", "cron": "0 * * * * *", "timeZone": "UTC",
                   "type": "HTTP", "enabled": false, "target": "http://localhost:8080/actuator/health"},
                  {"name": "old-archive", "cron": "0 0 1 * * *", "timeZone": "UTC",
                   "type": "BATCH", "enabled": false, "target": "archiveRuns"}]}}
                """;
        for (int i = 0; i < 4; i++) {
            server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess(threeJobs, HAL));
        }

        assertThat(commands.jobs(null, null, true, false)).isEqualTo("""
                NAME          CRON         ZONE  TYPE   ENABLED  TARGET
                health-check  0 * * * * *  UTC   HTTP   false    http://localhost:8080/actuator/health
                old-archive   0 0 1 * * *  UTC   BATCH  false    archiveRuns""");
        assertThat(commands.jobs("batch", "archive", true, false)).isEqualTo("""
                NAME         CRON         ZONE  TYPE   ENABLED  TARGET
                old-archive  0 0 1 * * *  UTC   BATCH  false    archiveRuns""");
        assertThat(commands.jobs("kafka", null, true, false)).isEqualTo("No paused KAFKA jobs.");
        assertThat(commands.jobs(null, "nightly", true, false))
                .isEqualTo("No paused jobs with \"nightly\" in the name.");
    }

    @Test
    void countsTheJobsOfEachTypeWithThePausedOnes() {
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess("""
                {"_embedded": {"jobs": [
                  {"name": "health-check", "type": "HTTP", "enabled": false},
                  {"name": "archive-runs", "type": "BATCH", "enabled": true},
                  {"name": "nightly-report", "type": "HTTP", "enabled": true},
                  {"name": "old-archive", "type": "BATCH", "enabled": false},
                  {"name": "ping", "type": "HTTP", "enabled": true}]}}
                """, HAL));
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess("""
                {"_embedded": {"jobs": [{"name": "audit", "type": "LOG", "enabled": true}]}}
                """, HAL));
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess("{}", HAL));

        assertThat(commands.types()).isEqualTo("""
                TYPE   JOBS  PAUSED
                BATCH  2     1
                HTTP   3     1
                ALL    5     2""");
        // With 1 type, the ALL row would only repeat it.
        assertThat(commands.types()).isEqualTo("""
                TYPE  JOBS  PAUSED
                LOG   1     0""");
        assertThat(commands.types())
                .isEqualTo("No jobs yet. Create one with: create --name ... --cron ... --type ... --target ...");
    }

    @Test
    void refusesARunsLimitTheServerWouldChange() {
        // No request reaches the server: the expectations stay empty and verify() passes.
        assertThat(commands.runs(null, null, 0, false)).isEqualTo("Error: --limit must be from 1 to 2000.");
        assertThat(commands.runs(null, null, -5, false)).isEqualTo("Error: --limit must be from 1 to 2000.");
        assertThat(commands.runs(null, null, 2001, false)).isEqualTo("Error: --limit must be from 1 to 2000.");
        server.verify();
    }

    @Test
    void saysSoWhenThereAreNoJobs() {
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess("{}", HAL));
        assertThat(commands.jobs(null, null, false, false)).startsWith("No jobs yet.");
    }

    @Test
    void nextShowsFireTimesInTheJobsZoneAcrossAClockChange() {
        // 2027-03-14 01:30 in New York, 30 minutes before clocks go forward 1 hour,
        // so 02:15 does not happen that day.
        commands.clock(Clock.fixed(Instant.parse("2027-03-14T06:30:00Z"), ZoneOffset.UTC));
        server.expect(requestTo("http://sk.test/api/jobs/hourly")).andRespond(withSuccess("""
                        {"name": "hourly", "cron": "0 15 * * * *", "timeZone": "America/New_York", "enabled": false}
                        """, HAL));

        assertThat(commands.next("hourly", 3, null)).isEqualTo("""
                Next fires of hourly (0 15 * * * *, America/New_York):
                2027-03-14 03:15:00 -04:00 (Sun)
                2027-03-14 04:15:00 -04:00 (Sun)
                2027-03-14 05:15:00 -04:00 (Sun)
                The job is paused, so none of these fires until resume NAME.""");
    }

    @Test
    void nextShowsTheSameFiresInAnotherZone() {
        // The same instants as above: 03:15 -04:00 in New York is 07:15 UTC.
        commands.clock(Clock.fixed(Instant.parse("2027-03-14T06:30:00Z"), ZoneOffset.UTC));
        server.expect(requestTo("http://sk.test/api/jobs/hourly")).andRespond(withSuccess("""
                        {"name": "hourly", "cron": "0 15 * * * *", "timeZone": "America/New_York", "enabled": true}
                        """, HAL));

        assertThat(commands.next("hourly", 2, "UTC")).isEqualTo("""
                Next fires of hourly (0 15 * * * *, America/New_York, shown in UTC):
                2027-03-14 07:15:00 +00:00 (Sun)
                2027-03-14 08:15:00 +00:00 (Sun)""");
        // A zone that is not 1 stops before any call to the server.
        assertThat(commands.next("hourly", 2, "Mars/Olympus"))
                .isEqualTo("Error: --in needs a time zone such as America/Whitehorse or UTC, got 'Mars/Olympus'.");
    }

    @Test
    void nextChecksTheCountAndReportsAMissingJob() {
        assertThat(commands.next("ping", 0, null)).isEqualTo("Error: --count must be from 1 to 100.");
        assertThat(commands.next("ping", 101, null)).isEqualTo("Error: --count must be from 1 to 100.");
        server.expect(requestTo("http://sk.test/api/jobs/missing"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"detail\": \"No job is named 'missing'.\"}"));
        assertThat(commands.next("missing", 5, null)).isEqualTo("Error 404: No job is named 'missing'.");
    }

    @Test
    void nextSaysSoWhenTheCronNeverFires() {
        // 30 February never comes.
        server.expect(requestTo("http://sk.test/api/jobs/never")).andRespond(withSuccess("""
                        {"name": "never", "cron": "0 0 0 30 2 *", "timeZone": "UTC", "enabled": true}
                        """, HAL));
        assertThat(commands.next("never", 5, null))
                .isEqualTo("Next fires of never (0 0 0 30 2 *, UTC):\nNone. The cron never fires again.");
    }

    private static final String PING = """
            {"name": "ping", "description": null, "cron": "0 * * * * *", "timeZone": "UTC",
             "type": "HTTP", "target": "https://example.org", "payload": "{}", "enabled": false,
             "concurrency": "ALLOW", "maxRetries": 2, "retryBackoffSeconds": 60, "timeoutSeconds": 90,
             "createdAt": "2027-01-01T00:00:00Z", "createdBy": "admin",
             "_links": {"self": {"href": "http://sk.test/api/jobs/ping"}}}
            """;

    @Test
    void exportWritesWhatImportCreatesAgain(@TempDir Path dir) throws IOException {
        // MockRestServiceServer takes every expectation before the 1st call.
        server.expect(requestTo("http://sk.test/api/jobs/ping")).andRespond(withSuccess(PING, HAL));
        server.expect(requestTo("http://sk.test/api/jobs"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"name": "ping-copy", "cron": "0 * * * * *", "timeZone": "UTC", "type": "HTTP",
                         "target": "https://example.org", "payload": "{}", "enabled": false, "concurrency": "ALLOW",
                         "maxRetries": 2, "retryBackoffSeconds": 60, "timeoutSeconds": 90}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"name\": \"ping-copy\"}", HAL));
        String exported = commands.export("ping");
        assertThat(exported)
                .startsWith("{\n  \"name\" : \"ping\",\n  \"cron\"")
                .doesNotContain("createdAt", "_links", "description");

        Path file = dir.resolve("ping.json");
        Files.writeString(file, exported.replace("\"ping\"", "\"ping-copy\""));
        assertThat(commands.importJob(file.toString(), null, false)).startsWith("Created.");
    }

    @Test
    void copyCreatesAPausedJobWithEveryOtherFieldKept() {
        server.expect(requestTo("http://sk.test/api/jobs/ping"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(PING.replace("\"enabled\": false", "\"enabled\": true"), HAL));
        server.expect(requestTo("http://sk.test/api/jobs"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"name": "ping-eu", "cron": "0 * * * * *", "timeZone": "UTC", "type": "HTTP",
                         "target": "https://example.org", "payload": "{}", "enabled": false, "concurrency": "ALLOW",
                         "maxRetries": 2, "retryBackoffSeconds": 60, "timeoutSeconds": 90}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"name\": \"ping-eu\", \"enabled\": false}", HAL));

        assertThat(commands.copy("ping", "ping-eu"))
                .startsWith("Created ping-eu, paused. Start it with: resume ping-eu\n");
    }

    @Test
    void copyNeedsANewNameAndReportsAMissingJob() {
        assertThat(commands.copy("ping", null))
                .isEqualTo("Error: copy needs the name of the copy, such as: copy ping ping-2");
        assertThat(commands.copy("ping", " ")).startsWith("Error: copy needs the name of the copy");
        assertThat(commands.copy("ping", "ping")).isEqualTo("Error: the copy needs a name other than ping.");

        server.expect(requestTo("http://sk.test/api/jobs/missing"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"detail\": \"No job is named 'missing'.\"}"));
        assertThat(commands.copy("missing", "other")).isEqualTo("Error 404: No job is named 'missing'.");
    }

    @Test
    void importCanRenameAndPauseWhatItCreates(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("ping.json");
        Files.writeString(file, """
                {"name": "ping", "cron": "0 * * * * *", "timeZone": "UTC", "type": "HTTP",
                 "target": "https://example.org", "enabled": true}
                """);
        server.expect(requestTo("http://sk.test/api/jobs"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"name": "ping-eu", "cron": "0 * * * * *", "timeZone": "UTC", "type": "HTTP",
                         "target": "https://example.org", "enabled": false}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"name\": \"ping-eu\", \"enabled\": false}", HAL));
        server.expect(requestTo("http://sk.test/api/jobs"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"name": "ping", "cron": "0 * * * * *", "timeZone": "UTC", "type": "HTTP",
                         "target": "https://example.org", "enabled": false}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"name\": \"ping\", \"enabled\": false}", HAL));

        // --name replaces the name in the file, and --paused creates the job paused whatever the file says.
        assertThat(commands.importJob(file.toString(), "ping-eu", true)).startsWith("Created.");
        assertThat(commands.importJob(file.toString(), null, true)).startsWith("Created.");
        // The file itself is not changed.
        assertThat(Files.readString(file)).contains("\"name\": \"ping\"").contains("\"enabled\": true");
        assertThat(commands.importJob(file.toString(), " ", false))
                .isEqualTo("Error: --name needs a name, such as: import ping.json --name ping-2");
    }

    @Test
    void importReadsAFileWithAByteOrderMark(@TempDir Path dir) throws IOException {
        // Windows PowerShell 5.1 writes "export ping > ping.json" as UTF-16LE with a byte order mark, and some
        // editors save UTF-8 with 1.
        String json = """
                {"name": "ping", "cron": "0 * * * * *", "timeZone": "UTC", "type": "HTTP",
                 "target": "https://example.org", "enabled": true}
                """;
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        byte[] utf16 = json.getBytes(StandardCharsets.UTF_16LE);
        Path withUtf8Bom = dir.resolve("utf8.json");
        Path withUtf16Bom = dir.resolve("utf16.json");
        Files.write(withUtf8Bom, concat(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, utf8));
        Files.write(withUtf16Bom, concat(new byte[] {(byte) 0xFF, (byte) 0xFE}, utf16));
        for (int i = 0; i < 2; i++) {
            server.expect(requestTo("http://sk.test/api/jobs"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(content().json(json, JsonCompareMode.STRICT))
                    .andRespond(withSuccess("{\"name\": \"ping\"}", HAL));
        }
        assertThat(commands.importJob(withUtf8Bom.toString(), null, false)).startsWith("Created.");
        assertThat(commands.importJob(withUtf16Bom.toString(), null, false)).startsWith("Created.");
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    @Test
    void importReportsABadFile(@TempDir Path dir) throws IOException {
        Path missing = dir.resolve("missing.json");
        assertThat(commands.importJob(missing.toString(), null, false)).startsWith("Error: cannot read " + missing);
        Path broken = dir.resolve("broken.json");
        Files.writeString(broken, "{\"name\": ");
        assertThat(commands.importJob(broken.toString(), null, false))
                .startsWith("Error: " + broken + " is not JSON: ");
        Path list = dir.resolve("list.json");
        Files.writeString(list, "[]");
        assertThat(commands.importJob(list.toString(), null, false))
                .isEqualTo("Error: " + list + " must hold 1 JSON object, as export writes it.");
    }

    @Test
    void updateChangesOnlyTheFieldsGivenAndKeepsTheRest() {
        server.expect(requestTo("http://sk.test/api/jobs/ping"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"name": "ping", "description": null, "cron": "0 * * * * *", "timeZone": "UTC",
                         "type": "HTTP", "target": "https://example.org", "payload": "{}", "enabled": false,
                         "concurrency": "ALLOW", "maxRetries": 2, "retryBackoffSeconds": 60, "timeoutSeconds": 90,
                         "createdAt": "2027-01-01T00:00:00Z", "createdBy": "admin",
                         "updatedAt": "2027-01-02T00:00:00Z", "updatedBy": "admin",
                         "_links": {"self": {"href": "http://sk.test/api/jobs/ping"}}}
                        """, HAL));
        server.expect(requestTo("http://sk.test/api/jobs/ping"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(content().json("""
                        {"name": "ping", "cron": "0 */5 * * * *", "timeZone": "America/Whitehorse",
                         "type": "HTTP", "target": "https://example.org", "payload": "{}", "enabled": false,
                         "concurrency": "ALLOW", "maxRetries": 0, "retryBackoffSeconds": 60, "timeoutSeconds": 90}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"name\": \"ping\", \"cron\": \"0 */5 * * * *\"}", HAL));

        String out = commands.update("ping", "0 */5 * * * *", "America/Whitehorse", null, "", 0, null);
        assertThat(out).startsWith("Updated.").contains("cron                 0 */5 * * * *");
    }

    @Test
    void updateNeedsAChangeAndReportsAMissingJob() {
        assertThat(commands.update("ping", null, " ", null, null, null, ""))
                .isEqualTo("Error: give 1 or more of --cron, --zone, --target, --payload, --retries, --description.");

        server.expect(requestTo("http://sk.test/api/jobs/missing"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"detail\": \"No job is named 'missing'.\"}"));
        assertThat(commands.update("missing", "0 0 * * * *", null, null, null, null, null))
                .isEqualTo("Error 404: No job is named 'missing'.");
    }

    @Test
    void createsAJobWithOnlyTheFieldsGiven() {
        server.expect(requestTo("http://sk.test/api/jobs"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"name": "ping", "cron": "0 * * * * *", "type": "HTTP",
                         "target": "https://example.org", "maxRetries": 2}
                        """, JsonCompareMode.STRICT))
                .andRespond(withStatus(HttpStatus.CREATED)
                        .contentType(HAL)
                        .body("{\"name\": \"ping\", \"cron\": \"0 * * * * *\", \"enabled\": true}"));

        String out = commands.create("ping", "0 * * * * *", "http", "https://example.org", null, "", 2, null);
        assertThat(out).startsWith("Created.").contains("name                 ping");
    }

    @Test
    void createsAJobWithADescription() {
        server.expect(requestTo("http://sk.test/api/jobs"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"name": "archive-runs", "cron": "0 0 3 * * *", "type": "BATCH",
                         "target": "archiveRuns", "description": "Archives finished runs older than 30 days"}
                        """, JsonCompareMode.STRICT))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(HAL).body("""
                                {"name": "archive-runs", "description": "Archives finished runs older than 30 days"}
                                """));

        String out = commands.create(
                "archive-runs",
                "0 0 3 * * *",
                "batch",
                "archiveRuns",
                null,
                null,
                null,
                "Archives finished runs older than 30 days");
        assertThat(out).startsWith("Created.").contains("Archives finished runs older than 30 days");
    }

    @Test
    void triggersARun() {
        server.expect(requestTo("http://sk.test/api/jobs/ping/runs"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(HAL).body("{\"id\": 42}"));
        assertThat(commands.trigger("ping", null)).isEqualTo("Queued run 42 of ping.");
    }

    @Test
    void filtersRuns() {
        server.expect(requestTo("http://sk.test/api/runs?size=5&job=ping&status=FAILED"))
                .andRespond(withSuccess("""
                        {"_embedded": {"runs": [{"id": 7, "jobName": "ping", "status": "FAILED",
                          "trigger": "SCHEDULE", "attempt": 1, "scheduledFor": "2026-03-01T12:00:00Z",
                          "finishedAt": null}]}}
                        """, HAL));
        assertThat(commands.runs("ping", "FAILED", 5, false))
                .contains("7   ping  FAILED  SCHEDULE  1        2026-03-01T12:00:00Z  -");
    }

    @Test
    void printsJobsAndRunsAsCsv() {
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess("""
                {"_embedded": {"jobs": [
                  {"name": "nightly-report", "cron": "0 0 2 * * *", "timeZone": "UTC",
                   "type": "HTTP", "enabled": false, "target": "https://example.org/report?a=1,2"},
                  {"name": "health-check", "cron": "0 * * * * *", "timeZone": "UTC",
                   "type": "HTTP", "enabled": true, "target": "http://localhost:8080/actuator/health"}]}}
                """, HAL));
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(withSuccess("{}", HAL));
        server.expect(requestTo("http://sk.test/api/runs?size=5&job=ping")).andRespond(withSuccess("""
                        {"_embedded": {"runs": [{"id": 7, "jobName": "ping", "status": "FAILED",
                          "trigger": "SCHEDULE", "attempt": 1, "scheduledFor": "2026-03-01T12:00:00Z",
                          "finishedAt": null}]}}
                        """, HAL));
        server.expect(requestTo("http://sk.test/api/runs?size=5")).andRespond(withSuccess("{}", HAL));

        // The filters still apply, a comma in a cell puts it in quotes, a missing value is an empty cell, and an
        // empty list prints only the header.
        assertThat(commands.jobs(null, null, true, true))
                .isEqualTo("NAME,CRON,ZONE,TYPE,ENABLED,TARGET\n"
                        + "nightly-report,0 0 2 * * *,UTC,HTTP,false,\"https://example.org/report?a=1,2\"");
        assertThat(commands.jobs(null, null, false, true)).isEqualTo("NAME,CRON,ZONE,TYPE,ENABLED,TARGET");
        assertThat(commands.runs("ping", null, 5, true))
                .isEqualTo("ID,JOB,STATUS,TRIGGER,ATTEMPT,SCHEDULED,FINISHED\n"
                        + "7,ping,FAILED,SCHEDULE,1,2026-03-01T12:00:00Z,");
        assertThat(commands.runs(null, null, 5, true)).isEqualTo("ID,JOB,STATUS,TRIGGER,ATTEMPT,SCHEDULED,FINISHED");
    }

    @Test
    void readsARunStatusInAnyCaseAndRefusesAnUnknownOne() {
        server.expect(requestTo("http://sk.test/api/runs?size=5&status=TIMED_OUT"))
                .andRespond(withSuccess("{}", HAL));
        assertThat(commands.runs(null, " timed_out ", 5, false)).isEqualTo("No runs match.");
        // No request reaches the server for a status that is not 1 of its 6.
        assertThat(commands.runs(null, "broken", 5, false))
                .isEqualTo("Error: --status must be 1 of QUEUED, RUNNING, SUCCEEDED, FAILED, TIMED_OUT, SKIPPED,"
                        + " got 'broken'.");
        server.verify();
    }

    @Test
    void turnsAProblemDetailIntoOneLine() {
        server.expect(requestTo("http://sk.test/api/jobs/missing"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"status\": 404, \"detail\": \"No job is named 'missing'.\"}"));
        assertThat(commands.job("missing")).isEqualTo("Error 404: No job is named 'missing'.");
    }

    @Test
    void saysSoWhenTheServerIsDown() {
        server.expect(requestTo("http://sk.test/api/jobs")).andRespond(request -> {
            throw new ConnectException("Connection refused");
        });
        assertThat(commands.jobs(null, null, false, false)).startsWith("Cannot reach the server.");
    }

    @Test
    void showsHistoryNewestFirst() {
        server.expect(requestTo("http://sk.test/api/jobs/ping/history")).andRespond(withSuccess("""
                        {"_embedded": {"revisions": [
                          {"revision": 2, "change": "UPDATE", "changedAt": "2026-03-02T00:00:00Z", "changedBy": "admin",
                           "job": {"cron": "0 0 * * * *", "enabled": false}},
                          {"revision": 1, "change": "INSERT", "changedAt": "2026-03-01T00:00:00Z", "changedBy": "admin",
                           "job": {"cron": "0 * * * * *", "enabled": true}}]}}
                        """, HAL));
        assertThat(commands.history("ping", false).lines())
                .hasSize(3)
                .element(1)
                .asString()
                .startsWith("2    UPDATE");
    }

    @Test
    void printsHistoryAsCsv() {
        server.expect(requestTo("http://sk.test/api/jobs/ping/history")).andRespond(withSuccess("""
                        {"_embedded": {"revisions": [
                          {"revision": 2, "change": "UPDATE", "changedAt": "2026-03-02T00:00:00Z", "changedBy": null,
                           "job": {"cron": "0 0 9 * * MON,FRI", "enabled": false}},
                          {"revision": 1, "change": "INSERT", "changedAt": "2026-03-01T00:00:00Z", "changedBy": "admin",
                           "job": {"cron": "0 * * * * *", "enabled": true}}]}}
                        """, HAL));
        server.expect(requestTo("http://sk.test/api/jobs/new/history")).andRespond(withSuccess("{}", HAL));

        // The newest 1st as in the table, a comma in a cron puts it in quotes, and a change with no user is empty.
        assertThat(commands.history("ping", true))
                .isEqualTo("REV,CHANGE,WHEN,WHO,CRON,ENABLED\n"
                        + "2,UPDATE,2026-03-02T00:00:00Z,,\"0 0 9 * * MON,FRI\",false\n"
                        + "1,INSERT,2026-03-01T00:00:00Z,admin,0 * * * * *,true");
        assertThat(commands.history("new", true)).isEqualTo("REV,CHANGE,WHEN,WHO,CRON,ENABLED");
    }

    @Test
    void showsARunWithItsOutput() {
        server.expect(requestTo("http://sk.test/api/runs/7")).andRespond(withSuccess("""
                        {"id": 7, "jobName": "ping", "status": "FAILED", "trigger": "SCHEDULE", "attempt": 2,
                         "scheduledFor": "2026-03-01T12:00:00Z", "notBefore": "2026-03-01T12:00:30Z",
                         "startedAt": "2026-03-01T12:00:31Z", "finishedAt": "2026-03-01T12:00:32Z",
                         "owner": "node-a", "output": "HTTP 503 from https://example.org\\nRetry-After: 60\\n"}
                        """, HAL));
        assertThat(commands.run(7, false)).isEqualTo("""
                id                   7
                jobName              ping
                status               FAILED
                trigger              SCHEDULE
                attempt              2
                scheduledFor         2026-03-01T12:00:00Z
                notBefore            2026-03-01T12:00:30Z
                startedAt            2026-03-01T12:00:31Z
                finishedAt           2026-03-01T12:00:32Z
                owner                node-a
                output
                HTTP 503 from https://example.org
                Retry-After: 60""");
    }

    @Test
    void escapesTerminalControlsInARunsOutput() {
        // The output is the body that the target sent back: ESC [ 2 J clears the screen, a carriage return lets
        // the rest overwrite the line, U+202E shows the rest of the line right to left.
        String body = "ok\\u001b[2J\\rFAKE\\u202ednuof\\nline 2\\tend";
        for (int i = 0; i < 2; i++) {
            server.expect(requestTo("http://sk.test/api/runs/9")).andRespond(withSuccess("""
                            {"id": 9, "jobName": "ping", "status": "SUCCEEDED", "output": "%s"}
                            """.formatted(body), HAL));
        }
        assertThat(commands.run(9, false))
                .endsWith("output\nok\\u001B[2J\\u000DFAKE\\u202Ednuof\nline 2\tend")
                .doesNotContain("\u001b", "\r", "\u202e");
        // --output-only is for pipes, so it keeps the output as stored.
        assertThat(commands.run(9, true)).isEqualTo("ok\u001b[2J\rFAKE\u202ednuof\nline 2\tend");
    }

    @Test
    void showsAQueuedRunWithDashes() {
        server.expect(requestTo("http://sk.test/api/runs/8")).andRespond(withSuccess("""
                        {"id": 8, "jobName": "ping", "status": "QUEUED", "trigger": "MANUAL", "attempt": 1,
                         "scheduledFor": "2026-03-01T12:00:00Z", "notBefore": "2026-03-01T12:00:00Z",
                         "startedAt": null, "finishedAt": null, "owner": null, "output": null}
                        """, HAL));
        assertThat(commands.run(8, false).lines())
                .contains("startedAt            -", "owner                -", "output               -");
    }

    @Test
    void printsOnlyTheOutputOfARun() {
        server.expect(requestTo("http://sk.test/api/runs/7")).andRespond(withSuccess("""
                        {"id": 7, "jobName": "ping", "status": "FAILED",
                         "output": "HTTP 503 from https://example.org\\nRetry-After: 60\\n"}
                        """, HAL));
        server.expect(requestTo("http://sk.test/api/runs/8")).andRespond(withSuccess("""
                        {"id": 8, "jobName": "ping", "status": "QUEUED", "output": null}
                        """, HAL));
        server.expect(requestTo("http://sk.test/api/runs/99"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"status\": 404, \"detail\": \"No run has the id 99.\"}"));

        // The output as stored, without its last line break, and nothing else.
        assertThat(commands.run(7, true)).isEqualTo("HTTP 503 from https://example.org\nRetry-After: 60");
        // A run with no output yet prints nothing, not "-".
        assertThat(commands.run(8, true)).isEmpty();
        assertThat(commands.run(99, true)).isEqualTo("Error 404: No run has the id 99.");
    }

    @Test
    void saysSoWhenARunDoesNotExist() {
        server.expect(requestTo("http://sk.test/api/runs/99"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"status\": 404, \"detail\": \"No run has the id 99.\"}"));
        assertThat(commands.run(99, false)).isEqualTo("Error 404: No run has the id 99.");
    }

    @Test
    void triggerWaitsForTheRunToEnd() {
        int[] pauses = {0};
        commands.pause(() -> pauses[0]++);
        server.expect(requestTo("http://sk.test/api/jobs/ping/runs"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(HAL).body("""
                        {"id": 42, "status": "QUEUED"}"""));
        server.expect(requestTo("http://sk.test/api/runs/42")).andRespond(withSuccess("""
                        {"id": 42, "status": "RUNNING"}""", HAL));
        server.expect(requestTo("http://sk.test/api/runs/42")).andRespond(withSuccess("""
                        {"id": 42, "jobName": "ping", "status": "SUCCEEDED", "trigger": "MANUAL", "attempt": 1,
                         "output": "HTTP 200"}""", HAL));
        String out = commands.trigger("ping", 30);
        assertThat(out.lines()).startsWith("Queued run 42 of ping.", "id                   42");
        assertThat(out.lines()).contains("status               SUCCEEDED", "output               HTTP 200");
        assertThat(pauses[0]).isEqualTo(2);
    }

    @Test
    void triggerStopsWaitingAtTheLimit() {
        commands.pause(() -> {});
        server.expect(requestTo("http://sk.test/api/jobs/ping/runs"))
                .andRespond(
                        withStatus(HttpStatus.CREATED).contentType(HAL).body("{\"id\": 42, \"status\": \"QUEUED\"}"));
        server.expect(requestTo("http://sk.test/api/runs/42"))
                .andRespond(withSuccess("{\"id\": 42, \"status\": \"QUEUED\"}", HAL));
        server.expect(requestTo("http://sk.test/api/runs/42"))
                .andRespond(withSuccess("{\"id\": 42, \"status\": \"RUNNING\"}", HAL));
        assertThat(commands.trigger("ping", 2))
                .isEqualTo("Queued run 42 of ping.\nStill RUNNING after 2 seconds. Run: schedkeel run 42");
    }

    @Test
    void triggerRefusesAWaitBelow1() {
        assertThat(commands.trigger("ping", 0)).isEqualTo("Error: --wait needs 1 or more seconds.");
    }
}
