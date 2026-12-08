package com.lld.movieticket.model;

import java.time.Duration;
import java.util.Objects;

public record Movie(String id, String title, Duration duration, String language) {

    public Movie {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(language, "language");
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("duration must be positive");
        }
    }
}
