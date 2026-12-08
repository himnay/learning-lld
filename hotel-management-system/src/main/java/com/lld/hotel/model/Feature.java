package com.lld.hotel.model;

/**
 * Room features a guest can ask for. These are preferences, met when a matching room is free at check-in.
 * Needs that must be guaranteed, such as an accessible room, are room types instead: the inventory counts and
 * promises types, so a feature flag could be double-promised while a type cannot.
 */
public enum Feature {
    SEA_VIEW,
    QUIET,
    BATHTUB
}
