package com.lld.bookstore.catalog;

import java.util.ArrayList;
import java.util.List;

/** Category paths: "Fiction/Fantasy" is inside "Fiction", and a filter on a category includes everything below it. */
public final class Categories {

    private Categories() {
    }

    public static List<String> withAncestors(String path) {
        List<String> paths = new ArrayList<>();
        int slash = -1;
        while ((slash = path.indexOf('/', slash + 1)) >= 0) {
            paths.add(path.substring(0, slash));
        }
        paths.add(path);
        return paths;
    }

    public static boolean isWithin(String path, String ancestor) {
        return path.equals(ancestor) || path.startsWith(ancestor + "/");
    }

    /** The last part of a path, for display: "Epic Fantasy". */
    public static String leaf(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
