package com.lld.filestorage.drive;

/** A person with a drive; {@code rootFolderId} is their "My Drive" folder. */
public record User(String id, String name, String rootFolderId) {
}
