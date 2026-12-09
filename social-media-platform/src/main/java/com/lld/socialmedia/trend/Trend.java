package com.lld.socialmedia.trend;

/**
 * A trending hashtag.
 *
 * @param mentions users who used it in the window (estimated: never fewer than counted, see {@link CountMinSketch})
 * @param expected what the baseline predicts for a window of this length
 * @param velocity (mentions + s) / (expected + s): how far above normal it is, smoothed so tiny counts cannot spike
 */
public record Trend(String hashtag, long mentions, double expected, double velocity) {
}
