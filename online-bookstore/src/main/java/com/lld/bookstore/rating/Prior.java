package com.lld.bookstore.rating;

/**
 * What the store believes about a book before reading its reviews: the mean star rating across the store, worth
 * {@code weight} imaginary reviews. A book with three reviews is pulled hard toward the mean; one with three thousand
 * barely moves.
 */
public record Prior(double mean, int weight) {

    public Prior {
        if (weight < 1 || mean < 1 || mean > 5) {
            throw new IllegalArgumentException("A prior needs a mean from 1 to 5 and a weight of at least 1");
        }
    }

    /** (weight x mean + sum of stars) / (weight + number of ratings). */
    public double bayesian(long sum, int count) {
        return (weight * mean + sum) / (weight + count);
    }
}
