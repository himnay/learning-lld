package com.lld.bookstore.rating;

/**
 * A review as callers see it: an immutable copy. Stars and text are the published version when there is one,
 * otherwise the version waiting for moderation (shown only to its author).
 *
 * @param editPending a newer version is waiting for moderation while this one stays live
 */
public record ReviewView(String id, String workId, String customerId, int stars, String text, boolean verified,
                         Status status, int helpful, int unhelpful, boolean editPending, String rejection) {

    public enum Status { PENDING, PUBLISHED, REJECTED }
}
