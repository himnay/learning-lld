package com.lld.splitwise.model;

import java.util.Set;

/** Read-only view of a group handed to callers; the mutable ledger stays inside the service. */
public record Group(String id, String name, Set<String> memberIds) {

    public Group {
        memberIds = Set.copyOf(memberIds);
    }
}
