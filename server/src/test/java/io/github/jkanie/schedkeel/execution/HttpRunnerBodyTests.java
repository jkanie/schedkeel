package io.github.jkanie.schedkeel.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.jkanie.schedkeel.job.ConcurrencyPolicy;
import io.github.jkanie.schedkeel.job.JobDefinition;
import io.github.jkanie.schedkeel.job.JobType;
import io.github.jkanie.schedkeel.run.Run;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

class HttpRunnerBodyTests {

    private static final int MAX_OUTPUT = 100;

    private HttpServer server;
    private final AtomicLong written = new AtomicLong();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/endless", exchange -> {
            // Up to 1 GB in 64 KB pieces, with no length up front.
            exchange.sendResponseHeaders(200, 0);
            byte[] piece = new byte[64 * 1024];
            Arrays.fill(piece, (byte) 'a');
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < 16_384; i++) {
                    out.write(piece);
                    written.addAndGet(piece.length);
                }
            } catch (IOException closedByTheRunner) {
                // The runner stops reading and closes the connection.
            }
        });
        server.createContext("/fail", exchange -> {
            byte[] body = "boom".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/latin1", exchange -> {
            byte[] body = "caf\u00e9".getBytes(StandardCharsets.ISO_8859_1);
            exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=ISO-8859-1");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/echo", exchange -> {
            byte[] body = (exchange.getRequestMethod() + " "
                            + exchange.getRequestHeaders().getFirst("X-Schedkeel-Run") + " "
                            + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/empty", exchange -> {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private String run(String path) {
        return run(path, new JdkClientHttpRequestFactory(), null);
    }

    private String run(String path, ClientHttpRequestFactory factory) {
        return run(path, factory, null);
    }

    private String run(String path, ClientHttpRequestFactory factory, String payload) {
        var props = new ExecutionProperties(
                true,
                Duration.ofSeconds(1),
                1,
                MAX_OUTPUT,
                Duration.ofHours(1),
                new ExecutionProperties.Http(List.of()));
        var runner = new HttpRunner(RestClient.builder().requestFactory(factory), props);
        var job = new JobDefinition(
                1,
                "probe",
                "0 * * * * *",
                "UTC",
                JobType.HTTP,
                "http://127.0.0.1:" + server.getAddress().getPort() + path,
                payload,
                true,
                ConcurrencyPolicy.FORBID,
                0,
                30,
                60);
        Run run = mock(Run.class);
        when(run.getId()).thenReturn(7L);
        return runner.run(job, run);
    }

    @ParameterizedTest
    @MethodSource("factories")
    void readsOnlyTheStartOfALongBody(ClientHttpRequestFactory factory) {
        // Before, the runner read all 1 GB into memory. Closing the whole response would also
        // read the rest, to keep the connection, so the server here would write all of it.
        String output = run("/endless", factory);
        // 4 bytes per character a run keeps, plus 1 character: enough for the cut to show.
        assertThat(output).startsWith("HTTP 200\naaaa").hasSize("HTTP 200\n".length() + (MAX_OUTPUT + 1) * 4);
        assertThat(written.get()).isLessThan(64L * 1024 * 1024);
    }

    static List<ClientHttpRequestFactory> factories() {
        return List.of(new JdkClientHttpRequestFactory(), new SimpleClientHttpRequestFactory());
    }

    @Test
    void aStatusOutside2xxStillFailsWithItsBody() {
        assertThatThrownBy(() -> run("/fail"))
                .isInstanceOf(JobFailedException.class)
                .hasMessage("HTTP 500\nboom");
    }

    @Test
    void readsTheCharsetTheResponseNames() {
        assertThat(run("/latin1")).isEqualTo("HTTP 200\ncaf\u00e9");
    }

    @Test
    void postsThePayloadWithTheRunHeader() {
        assertThat(run("/echo", new JdkClientHttpRequestFactory(), "{\"a\":1}"))
                .isEqualTo("HTTP 200\nPOST 7 {\"a\":1}");
    }

    @Test
    void anEmptyBodyGivesTheStatusAlone() {
        assertThat(run("/empty")).isEqualTo("HTTP 204");
    }
}
