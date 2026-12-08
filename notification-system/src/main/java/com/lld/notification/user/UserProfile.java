package com.lld.notification.user;

import com.lld.notification.model.Category;
import com.lld.notification.model.Channel;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Contact points, locale, time zone, quiet hours and per (category, channel) preferences. */
public final class UserProfile {

    private final String userId;
    private final String email;
    private final String phone;
    private final Locale locale;
    private final ZoneId zone;
    private final Set<String> deviceTokens = ConcurrentHashMap.newKeySet();
    private final Map<Category, Map<Channel, Boolean>> preferences = new ConcurrentHashMap<>();
    private final Map<String, String> attributes = new ConcurrentHashMap<>();
    private volatile QuietHours quietHours;

    public UserProfile(String userId, String email, String phone, Locale locale, ZoneId zone) {
        this.userId = Objects.requireNonNull(userId, "userId");
        this.email = email;
        this.phone = phone;
        this.locale = Objects.requireNonNull(locale, "locale");
        this.zone = Objects.requireNonNull(zone, "zone");
    }

    /** Mandatory categories are always on; otherwise the user's choice, or the category default. */
    public boolean isEnabled(Category category, Channel channel) {
        if (category.mandatory()) {
            return true;
        }
        Boolean choice = preferences.getOrDefault(category, Map.of()).get(channel);
        return choice != null ? choice : category.enabledByDefault();
    }

    public void setPreference(Category category, Channel channel, boolean enabled) {
        if (category.mandatory() && !enabled) {
            throw new IllegalArgumentException(category + " notifications cannot be turned off");
        }
        preferences.computeIfAbsent(category, c -> new ConcurrentHashMap<>()).put(channel, enabled);
    }

    /** Where a channel reaches this user: one email, one phone, every registered device, or the in-app inbox. */
    public List<String> addresses(Channel channel) {
        return switch (channel) {
            case EMAIL -> email == null ? List.of() : List.of(email);
            case SMS -> phone == null ? List.of() : List.of(phone);
            case PUSH -> deviceTokens.stream().sorted().toList();
            case IN_APP -> List.of(userId);
        };
    }

    public void addDeviceToken(String token) {
        deviceTokens.add(Objects.requireNonNull(token, "token"));
    }

    public void removeDeviceToken(String token) {
        deviceTokens.remove(token);
    }

    public List<String> deviceTokens() {
        return deviceTokens.stream().sorted().toList();
    }

    /** Profile data templates can use, e.g. {{firstName}}; request variables override them. */
    public void setAttribute(String name, String value) {
        attributes.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
    }

    public Map<String, String> attributes() {
        return Map.copyOf(attributes);
    }

    public void setQuietHours(QuietHours quietHours) {
        this.quietHours = quietHours;
    }

    public QuietHours quietHours() {
        return quietHours;
    }

    public String userId() {
        return userId;
    }

    public String email() {
        return email;
    }

    public String phone() {
        return phone;
    }

    public Locale locale() {
        return locale;
    }

    public ZoneId zone() {
        return zone;
    }
}
