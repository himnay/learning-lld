package com.lld.otp;

import java.time.Duration;

/** Waits as people read them, rounded up: "45 s" below a minute, "15 min" below two hours, then "4 h". */
public final class Waits {

    private Waits() {
    }

    public static String describe(Duration wait) {
        long seconds = Math.max(1, (wait.toMillis() + 999) / 1000);
        if (seconds < 60) {
            return seconds + " s";
        }
        long minutes = (seconds + 59) / 60;
        return minutes < 120 ? minutes + " min" : (minutes + 59) / 60 + " h";
    }
}
