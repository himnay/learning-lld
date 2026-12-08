package com.lld.hotel.model;

/**
 * What guests book: a category of rooms. {@code rank} orders categories for upgrades (higher is better).
 */
public record RoomType(String code, String name, int maxGuests, Money baseRate, int rank) { }
