package com.lld.socialmedia.notify;

import java.time.Instant;
import java.util.List;

/**
 * One line of a user's notifications, as they would see it now.
 *
 * @param actors who did it, newest first, without anyone the recipient has since blocked or muted
 */
public record Notification(long id, NotificationType type, Long postId, List<String> actors, String text, boolean read,
                           Instant at) {
}
