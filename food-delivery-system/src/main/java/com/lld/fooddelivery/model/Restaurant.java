package com.lld.fooddelivery.model;

import com.lld.fooddelivery.geo.GeoPoint;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class Restaurant {

    private final String id;
    private final String name;
    private final GeoPoint location;
    private final Set<String> cuisines;
    private final OpeningHours hours;
    private final Duration prepTime;
    private final double deliveryRadiusKm;
    private final Map<String, MenuItem> menu = new LinkedHashMap<>();
    private final Rating rating = new Rating();
    private volatile boolean paused;

    public Restaurant(String id, String name, GeoPoint location, Set<String> cuisines, OpeningHours hours,
                      Duration prepTime, double deliveryRadiusKm) {
        this.id = id;
        this.name = name;
        this.location = location;
        this.cuisines = cuisines.stream().map(c -> c.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        this.hours = hours;
        this.prepTime = prepTime;
        this.deliveryRadiusKm = deliveryRadiusKm;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public GeoPoint location() {
        return location;
    }

    public Set<String> cuisines() {
        return cuisines;
    }

    public Duration prepTime() {
        return prepTime;
    }

    public double deliveryRadiusKm() {
        return deliveryRadiusKm;
    }

    public Rating rating() {
        return rating;
    }

    /** Busy kitchens pause new orders without changing their opening hours. */
    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean acceptsOrdersAt(Instant now) {
        return !paused && hours.isOpenAt(now);
    }

    public boolean deliversTo(GeoPoint point) {
        return location.distanceKm(point) <= deliveryRadiusKm;
    }

    public synchronized void addItem(MenuItem item) {
        if (!item.restaurantId().equals(id)) {
            throw new IllegalArgumentException(item.name() + " belongs to another restaurant");
        }
        menu.put(item.id(), item);
    }

    public synchronized List<MenuItem> menu() {
        return new ArrayList<>(menu.values());
    }
}
