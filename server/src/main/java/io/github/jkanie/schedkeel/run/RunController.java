package io.github.jkanie.schedkeel.run;

import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

import io.github.jkanie.schedkeel.job.JobCatalog;
import io.github.jkanie.schedkeel.job.JobDefinition;
import io.github.jkanie.schedkeel.job.JobNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RunController {

    private final RunService runs;
    private final JobCatalog jobs;
    private final PagedResourcesAssembler<Run> pages;
    private final Clock clock;

    RunController(RunService runs, JobCatalog jobs, PagedResourcesAssembler<Run> pages, Clock clock) {
        this.runs = runs;
        this.jobs = jobs;
        this.pages = pages;
        this.clock = clock;
    }

    @GetMapping("/api/runs")
    PagedModel<EntityModel<RunResource>> list(
            @RequestParam(required = false) String job,
            @RequestParam(required = false) RunStatus status,
            @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        check(job, pageable);
        return pages.toModel(runs.page(job, status, pageable), RunController::toModel);
    }

    @GetMapping("/api/runs/{id}")
    EntityModel<RunResource> get(@PathVariable long id) {
        return toModel(runs.get(id));
    }

    /** The properties a runs list can be sorted by. */
    static final List<String> SORTABLE = List.of(
            "id",
            "jobId",
            "jobName",
            "status",
            "triggerSource",
            "attempt",
            "scheduledFor",
            "notBefore",
            "startedAt",
            "finishedAt");

    /**
     * Refuses what used to reach the database and fail there with 500: a NUL
     * character (U+0000), which PostgreSQL text cannot hold, a sort by a column
     * that does not exist, the last int page, whose next page number overflows.
     */
    static void check(String job, Pageable pageable) {
        if (job != null && job.indexOf('\0') >= 0) {
            throw new InvalidRunQueryException("job must not hold a NUL character (U+0000).");
        }
        for (Sort.Order order : pageable.getSort()) {
            if (!SORTABLE.contains(order.getProperty())) {
                throw new InvalidRunQueryException("Runs can be sorted by " + String.join(", ", SORTABLE)
                        + ", each with asc or desc, not '" + order.getProperty().replace('\0', '?') + "'.");
            }
        }
        if (pageable.isPaged() && pageable.getPageNumber() == Integer.MAX_VALUE) {
            throw new InvalidRunQueryException("page must be less than " + Integer.MAX_VALUE + ".");
        }
    }

    /** Queues a run of the job now, outside its schedule. */
    @PostMapping("/api/jobs/{name}/runs")
    ResponseEntity<EntityModel<RunResource>> trigger(@PathVariable String name) {
        JobDefinition job = jobs.findByName(name).orElseThrow(() -> new JobNotFoundException(name));
        EntityModel<RunResource> model = toModel(runs.enqueue(job, TriggerSource.MANUAL, Instant.now(clock)));
        return ResponseEntity.created(model.getRequiredLink("self").toUri()).body(model);
    }

    static EntityModel<RunResource> toModel(Run run) {
        return EntityModel.of(
                RunResource.of(run),
                linkTo(methodOn(RunController.class).get(run.getId())).withSelfRel(),
                linkTo(methodOn(RunController.class).list(run.getJobName(), null, Pageable.unpaged()))
                        .withRel("job-runs"));
    }
}
