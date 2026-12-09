package com.lld.bookstore.rating;

import java.util.List;

/**
 * A work's ratings for display.
 *
 * @param average  the plain mean of published stars, shown as "4.3 out of 5"
 * @param bayesian the mean pulled toward the store's prior, used for ranking
 * @param percent  share of ratings for 1 to 5 stars; whole numbers that always add up to 100 (or all 0)
 */
public record RatingSummary(String workId, int count, double average, double bayesian, List<Integer> percent) {

    public double stars() {
        return Math.round(average * 10) / 10.0;
    }

    public int percent(int stars) {
        return percent.get(stars - 1);
    }
}
