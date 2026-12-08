package com.lld.filestorage.drive;

import java.time.Duration;

/** The drive's rules in one place. */
public record DriveSettings(int keepVersions, Duration trashLifetime, Duration uploadLifetime,
                            Duration garbageGracePeriod, int maxChunkSize, int maxNameLength) {

    public DriveSettings {
        if (keepVersions < 1) {
            throw new IllegalArgumentException("A file must keep at least one version");
        }
        if (maxChunkSize < 1 || maxNameLength < 1) {
            throw new IllegalArgumentException("Size limits must be positive");
        }
        if (trashLifetime.isNegative() || uploadLifetime.isNegative() || garbageGracePeriod.isNegative()) {
            throw new IllegalArgumentException("Durations cannot be negative");
        }
    }

    public static DriveSettings defaults() {
        return new DriveSettings(100, Duration.ofDays(30), Duration.ofHours(24), Duration.ofHours(24), 4 * 1024 * 1024,
                255);
    }

    public DriveSettings withKeepVersions(int versions) {
        return new DriveSettings(versions, trashLifetime, uploadLifetime, garbageGracePeriod, maxChunkSize,
                maxNameLength);
    }

    public DriveSettings withMaxChunkSize(int bytes) {
        return new DriveSettings(keepVersions, trashLifetime, uploadLifetime, garbageGracePeriod, bytes, maxNameLength);
    }
}
