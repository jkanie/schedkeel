package io.github.jkanie.schedkeel.run;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

class RunQueryCheckTests {

    private static final Pageable FIRST = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "id"));

    @Test
    void acceptsTheDefaultsAndEverySortableProperty() {
        assertThatCode(() -> RunController.check(null, FIRST)).doesNotThrowAnyException();
        assertThatCode(() -> RunController.check("nightly", Pageable.unpaged())).doesNotThrowAnyException();
        for (String property : RunController.SORTABLE) {
            assertThatCode(() -> RunController.check(null, PageRequest.of(0, 20, Sort.by(property))))
                    .as(property)
                    .doesNotThrowAnyException();
        }
        assertThatCode(() -> RunController.check(null, PageRequest.of(Integer.MAX_VALUE - 1, 20)))
                .doesNotThrowAnyException();
    }

    @Test
    void refusesWhatTheDatabaseCouldNotRun() {
        // Each of these gave 500 before.
        assertThatThrownBy(() -> RunController.check("a\0b", FIRST))
                .isInstanceOf(InvalidRunQueryException.class)
                .hasMessageContaining("job must not hold a NUL character");
        for (String property : new String[] {"nope", "job_name", "output", "id\0"}) {
            assertThatThrownBy(() -> RunController.check(null, PageRequest.of(0, 20, Sort.by(property))))
                    .as(property)
                    .isInstanceOf(InvalidRunQueryException.class)
                    .hasMessageContaining("Runs can be sorted by id, jobId, jobName");
        }
        assertThatThrownBy(() -> RunController.check(null, PageRequest.of(Integer.MAX_VALUE, 20)))
                .isInstanceOf(InvalidRunQueryException.class)
                .hasMessageContaining("page must be less than 2147483647");
    }
}
