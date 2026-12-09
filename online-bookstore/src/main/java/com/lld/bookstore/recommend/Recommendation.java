package com.lld.bookstore.recommend;

/** A suggested work and why it is suggested. */
public record Recommendation(String workId, String title, String reason) {
}
