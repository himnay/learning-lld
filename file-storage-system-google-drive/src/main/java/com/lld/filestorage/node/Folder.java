package com.lld.filestorage.node;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

public final class Folder extends Node {

    private final Set<String> children = new LinkedHashSet<>();

    public Folder(String id, String name, String parentId, String ownerId, Instant now) {
        super(id, name, parentId, ownerId, now);
    }

    public Set<String> children() {
        return Collections.unmodifiableSet(children);
    }

    public void addChild(String childId) {
        children.add(childId);
    }

    public void removeChild(String childId) {
        children.remove(childId);
    }
}
