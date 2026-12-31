package io.github.jkanie.schedkeel.run;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** Thrown for a runs query that the database cannot run. Maps to 400. */
class InvalidRunQueryException extends ErrorResponseException {

    private static final long serialVersionUID = 1L;

    InvalidRunQueryException(String detail) {
        super(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail), null);
    }
}
