package com.lld.filestorage.sync;

import java.time.Instant;
import java.util.Set;

/**
 * One entry of the change journal. It records who could see the node just before and just after the change, so
 * each person's devices learn about it, including people who just lost access and must remove their copy.
 */
public record Change(long sequence, String nodeId, ChangeKind kind, Instant at, Set<String> audienceBefore,
                     Set<String> audienceAfter) {

    public Change {
        audienceBefore = Set.copyOf(audienceBefore);
        audienceAfter = Set.copyOf(audienceAfter);
    }

    public boolean concerns(String userId) {
        return audienceBefore.contains(userId) || audienceAfter.contains(userId);
    }
}
