package com.lld.ecommerce.inventory;

import com.lld.ecommerce.model.Location;

import java.util.Objects;

/** A building that holds stock and ships parcels. */
public record Warehouse(String id, String name, Location location) {

    public Warehouse {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(location, "location");
    }

    @Override
    public String toString() {
        return id;
    }
}
