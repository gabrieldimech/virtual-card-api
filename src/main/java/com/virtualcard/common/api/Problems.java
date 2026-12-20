package com.virtualcard.common.api;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** Creates RFC 9457 problems whose {@code type} clients can rely on to tell errors apart. */
public final class Problems {

    private Problems() {}

    public static ProblemDetail of(HttpStatus status, String type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:virtual-card:problem:" + type));
        problem.setTitle(title);
        return problem;
    }
}
