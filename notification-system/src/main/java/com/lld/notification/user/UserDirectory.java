package com.lld.notification.user;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Stands in for the user/profile service. */
public final class UserDirectory {

    private final Map<String, UserProfile> profiles = new ConcurrentHashMap<>();

    public UserProfile register(UserProfile profile) {
        if (profiles.putIfAbsent(profile.userId(), profile) != null) {
            throw new IllegalArgumentException("User " + profile.userId() + " already exists");
        }
        return profile;
    }

    public Optional<UserProfile> find(String userId) {
        return Optional.ofNullable(profiles.get(userId));
    }

    /** Account deleted: queued messages for this user are suppressed at send time. */
    public void remove(String userId) {
        profiles.remove(userId);
    }
}
