package com.lld.bookstore.search;

import com.lld.bookstore.model.Isbn;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * An immutable piece of the index, Lucene style: built once from a batch of documents and never changed. An update
 * adds the new version to a new segment and marks the old one deleted in the snapshot's deletion sets; merging
 * rewrites live documents into one segment and drops the deleted ones.
 */
final class Segment {

    final List<WorkDoc> docs;
    /** Term to the ordinals of the documents that contain it, ascending. */
    final Map<String, int[]> postings;
    /** Total terms in each field across the segment, deleted documents included. */
    final long[] lengthSums = new long[Field.COUNT];
    final Map<String, Integer> byWork = new HashMap<>();
    final Map<Isbn, Integer> byIsbn = new HashMap<>();
    /** Autocomplete phrase to ordinals; a sorted map so a prefix is a range scan. */
    final NavigableMap<String, List<Integer>> phrases = new TreeMap<>();

    Segment(List<WorkDoc> documents) {
        docs = List.copyOf(documents);
        Map<String, List<Integer>> lists = new HashMap<>();
        for (int ord = 0; ord < docs.size(); ord++) {
            WorkDoc doc = docs.get(ord);
            for (String term : doc.terms().keySet()) {
                lists.computeIfAbsent(term, t -> new ArrayList<>()).add(ord);
            }
            for (int f = 0; f < Field.COUNT; f++) {
                lengthSums[f] += doc.lengths()[f];
            }
            byWork.put(doc.workId(), ord);
            for (EditionDoc edition : doc.editions()) {
                byIsbn.put(edition.isbn(), ord);
            }
            for (String phrase : doc.phrases()) {
                phrases.computeIfAbsent(phrase, p -> new ArrayList<>()).add(ord);
            }
        }
        Map<String, int[]> built = new HashMap<>();
        lists.forEach((term, ords) -> built.put(term, ords.stream().mapToInt(Integer::intValue).toArray()));
        postings = built;
    }
}
