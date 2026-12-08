package com.lld.notification.user;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Objects;

/** Local-time window (in the user's zone) in which non-urgent messages wait. May span midnight. */
public record QuietHours(LocalTime start, LocalTime end) {

    public QuietHours {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (start.equals(end)) {
            throw new IllegalArgumentException("Quiet hours need different start and end times");
        }
    }

    public boolean contains(LocalTime time) {
        return start.isBefore(end)
                ? !time.isBefore(start) && time.isBefore(end)
                : !time.isBefore(start) || time.isBefore(end); // e.g. 22:00-07:00
    }

    /** {@code at} itself if outside quiet hours, otherwise the instant they end. */
    public Instant nextAllowed(Instant at, ZoneId zone) {
        ZonedDateTime local = at.atZone(zone);
        if (!contains(local.toLocalTime())) {
            return at;
        }
        ZonedDateTime endsAt = local.with(end);
        if (!endsAt.isAfter(local)) {
            endsAt = endsAt.plusDays(1);
        }
        return endsAt.toInstant();
    }
}
