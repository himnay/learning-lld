package com.lld.bookstore.search;

/** Typo tolerance: how far apart two words are, and how far apart a query word may be from what it matches. */
final class EditDistance {

    private EditDistance() {
    }

    /**
     * Optimal string alignment distance: insertions, deletions, substitutions and swaps of neighbouring letters each
     * cost 1. Stops as soon as the answer must exceed {@code max} and then returns {@code max + 1}.
     */
    static int within(String a, String b, int max) {
        int n = a.length();
        int m = b.length();
        if (Math.abs(n - m) > max) {
            return max + 1;
        }
        int[] twoBack = new int[m + 1];
        int[] back = new int[m + 1];
        int[] row = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            back[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            row[0] = i;
            int best = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                row[j] = Math.min(Math.min(row[j - 1] + 1, back[j] + 1), back[j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    row[j] = Math.min(row[j], twoBack[j - 2] + 1);
                }
                best = Math.min(best, row[j]);
            }
            if (best > max) {
                return max + 1;
            }
            int[] spare = twoBack;
            twoBack = back;
            back = row;
            row = spare;
        }
        return Math.min(back[m], max + 1);
    }

    /** Edits a query word may contain: none up to 3 letters (too many short words are one edit apart), one up to 7, two from 8. */
    static int allowed(String word) {
        return word.length() <= 3 ? 0 : word.length() <= 7 ? 1 : 2;
    }
}
