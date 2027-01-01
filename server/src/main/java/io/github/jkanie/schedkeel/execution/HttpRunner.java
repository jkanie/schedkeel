package io.github.jkanie.schedkeel.execution;

import io.github.jkanie.schedkeel.job.JobDefinition;
import io.github.jkanie.schedkeel.job.JobType;
import io.github.jkanie.schedkeel.run.Run;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Calls the job's URL. Sends a POST with the payload as the body when the job
 * has a payload, a GET otherwise. Any status outside 2xx fails the run. Only
 * the start of the response body is read: enough bytes for the output that a
 * run keeps, 4 per character, plus 1 character such that the cut shows.
 */
@Component
class HttpRunner implements JobRunner {

    private final RestClient http;
    private final List<String> allowedHosts;
    private final int maxBodyBytes;

    HttpRunner(RestClient.Builder builder, ExecutionProperties props) {
        this.http = builder.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
        this.allowedHosts = props.http().allowedHosts().stream()
                .map(host -> host.toLowerCase(Locale.ROOT))
                .toList();
        this.maxBodyBytes = (int) Math.min(Integer.MAX_VALUE - 8, (props.maxOutput() + 1L) * 4);
    }

    @Override
    public JobType type() {
        return JobType.HTTP;
    }

    @Override
    public String run(JobDefinition job, Run run) {
        URI uri = URI.create(job.target());
        checkHost(uri);
        RestClient.RequestHeadersSpec<?> request = job.payload() == null
                ? http.get().uri(uri).header("X-Schedkeel-Run", String.valueOf(run.getId()))
                : http.post()
                        .uri(uri)
                        .header("X-Schedkeel-Run", String.valueOf(run.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(job.payload());
        // The whole body used to be read into 1 String before the output was cut to its limit,
        // so a URL that streams a large or endless response filled the memory. Closing the
        // response would read the rest to keep the connection, so only the body stream is
        // closed here, which drops the connection instead.
        return request.exchange(
                (sent, response) -> {
                    byte[] start;
                    try (InputStream body = response.getBody()) {
                        start = body.readNBytes(maxBodyBytes);
                    }
                    Charset charset = Optional.ofNullable(response.getHeaders().getContentType())
                            .map(MediaType::getCharset)
                            .orElse(StandardCharsets.UTF_8);
                    String text = new String(start, charset);
                    String summary = "HTTP " + response.getStatusCode().value() + (text.isEmpty() ? "" : "\n" + text);
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new JobFailedException(summary);
                    }
                    return summary;
                },
                false);
    }

    /** An empty allow-list allows every host. */
    void checkHost(URI uri) {
        if (allowedHosts.isEmpty()) {
            return;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!allowedHosts.contains(host)) {
            throw new JobFailedException("Host '" + host + "' is not in schedkeel.execution.http.allowed-hosts.");
        }
    }
}
