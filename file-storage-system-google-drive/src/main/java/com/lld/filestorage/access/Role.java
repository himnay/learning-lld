package com.lld.filestorage.access;

/** What a person may do with an item, from least to most. Each role includes the ones before it. */
public enum Role {
    VIEWER,
    EDITOR,
    OWNER;

    public boolean atLeast(Role other) {
        return compareTo(other) >= 0;
    }

    /** The stronger of two roles; null means no role. */
    public static Role max(Role a, Role b) {
        if (a == null) {
            return b;
        }
        return b == null || a.atLeast(b) ? a : b;
    }
}
