package com.lld.fooddelivery.model;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;

/**
 * A daily opening window in the restaurant's own time zone. The window may span midnight
 * (18:00-02:00); equal times mean open all day.
 */
public record OpeningHours(LocalTime opens, LocalTime closes, ZoneId zone) {

    public static OpeningHours daily(String opens, String closes, String zone) {
        return new OpeningHours(LocalTime.parse(opens), LocalTime.parse(closes), ZoneId.of(zone));
    }

    public boolean isOpenAt(Instant instant) {
        LocalTime local = instant.atZone(zone).toLocalTime();
        if (opens.equals(closes)) {
            return true;
        }
        return opens.isBefore(closes)
                ? !local.isBefore(opens) && local.isBefore(closes)
                : !local.isBefore(opens) || local.isBefore(closes);
    }
}
