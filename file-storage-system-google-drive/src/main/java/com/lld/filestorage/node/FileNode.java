package com.lld.filestorage.node;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** A file and its kept versions, oldest first; the last one is the current content. */
public final class FileNode extends Node {

    private final List<FileVersion> versions = new ArrayList<>();

    public FileNode(String id, String name, String parentId, String ownerId, FileVersion first) {
        super(id, name, parentId, ownerId);
        versions.add(first);
    }

    public FileVersion current() {
        return versions.getLast();
    }

    public List<FileVersion> versions() {
        return List.copyOf(versions);
    }

    public Optional<FileVersion> version(int number) {
        return versions.stream().filter(version -> version.number() == number).findFirst();
    }

    public int nextVersionNumber() {
        return current().number() + 1;
    }

    public void addVersion(FileVersion version) {
        versions.add(version);
    }

    /** Drops the oldest versions beyond {@code keep} (never the current one) and returns them. */
    public List<FileVersion> pruneTo(int keep) {
        List<FileVersion> removed = new ArrayList<>();
        while (versions.size() > Math.max(1, keep)) {
            removed.add(versions.removeFirst());
        }
        return removed;
    }

    /** Bytes charged to the owner: every kept version counts in full. */
    public long storedBytes() {
        return versions.stream().mapToLong(FileVersion::size).sum();
    }
}
