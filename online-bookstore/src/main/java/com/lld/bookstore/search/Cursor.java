package com.lld.bookstore.search;

import com.lld.bookstore.BookstoreException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Where a page ended: the snapshot it was read from, the sort key of its last hit, and the search it belongs to.
 * The next page starts strictly after that key ("search after"), so nothing repeats; offsets would repeat or skip
 * results whenever the index changed between pages.
 */
record Cursor(long snapshot, double first, double second, String workId, int search) {

    String encode() {
        String text = snapshot + ":" + Double.doubleToLongBits(first) + ":" + Double.doubleToLongBits(second) + ":"
                + search + ":" + workId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    static Cursor decode(String text, int expectedSearch) {
        Cursor cursor;
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8).split(":", 5);
            cursor = new Cursor(Long.parseLong(parts[0]), Double.longBitsToDouble(Long.parseLong(parts[1])),
                    Double.longBitsToDouble(Long.parseLong(parts[2])), parts[4], Integer.parseInt(parts[3]));
        } catch (RuntimeException e) {
            throw new BookstoreException("This page link is broken: please search again");
        }
        if (cursor.search != expectedSearch) {
            throw new BookstoreException("This page link belongs to a different search");
        }
        return cursor;
    }

    /** True when {@code key} comes after this cursor in the result order. */
    boolean before(double keyFirst, double keySecond, String keyWorkId) {
        int c = Double.compare(first, keyFirst);
        if (c == 0) {
            c = Double.compare(second, keySecond);
        }
        if (c == 0) {
            c = workId.compareTo(keyWorkId);
        }
        return c < 0;
    }
}
