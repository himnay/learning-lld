package com.lld.bookstore.search;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Turns text into index terms. The index and every query go through the same steps, so "Café Stories" finds a book
 * indexed as "cafe story". Stop words are kept: BM25 already gives "the" almost no weight, and titles such as "It"
 * or "The The" would vanish without them.
 */
public final class Analyzer {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");

    private Analyzer() {
    }

    /** Lower case, accents removed, apostrophes dropped: "Hitchhiker’s Café" becomes "hitchhikers cafe". */
    public static String normalize(String text) {
        String folded = MARKS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("");
        return folded.toLowerCase(Locale.ROOT).replace("'", "").replace("’", "");
    }

    /** Normalized words, not stemmed: what autocomplete matches, because people type the start of the real word. */
    public static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        for (String word : SEPARATORS.split(normalize(text))) {
            if (!word.isEmpty()) {
                words.add(word);
            }
        }
        return words;
    }

    /** Index terms: normalized words with plurals folded. */
    public static List<String> terms(String text) {
        return words(text).stream().map(Analyzer::stem).toList();
    }

    /**
     * A light English stemmer that folds plurals only: "stories" to "story", "boxes" to "box", "dragons" to "dragon".
     * It over-stems now and then ("atlas" to "atla"), which is harmless because queries are stemmed the same way.
     */
    static String stem(String word) {
        int n = word.length();
        if (n > 4 && word.endsWith("ies")) {
            return word.substring(0, n - 3) + "y";
        }
        if (n > 4 && (word.endsWith("ches") || word.endsWith("shes") || word.endsWith("sses") || word.endsWith("xes"))) {
            return word.substring(0, n - 2);
        }
        if (n > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us") && !word.endsWith("is")) {
            return word.substring(0, n - 1);
        }
        return word;
    }
}
