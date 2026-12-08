package com.lld.filestorage.drive;

import com.lld.filestorage.access.Role;

/** An item in a listing, with the role the person asking has on it. */
public record Entry(String id, String name, boolean folder, long size, int version, String ownerId, Role role) {
}
