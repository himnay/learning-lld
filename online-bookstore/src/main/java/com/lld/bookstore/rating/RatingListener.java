package com.lld.bookstore.rating;

/** Told when a work's published ratings change, so the search index can re-read them. Must be quick and must not call back. */
public interface RatingListener {

    void ratingChanged(String workId);
}
