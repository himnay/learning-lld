package com.lld.filestorage.drive;

/** A file someone pays for: the bytes of its kept versions, how many there are, and whether it is in the trash. */
public record StorageItem(String fileId, String name, long bytes, int versions, boolean inTrash) {
}
