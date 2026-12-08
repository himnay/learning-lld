package com.lld.movieticket.model;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record Cinema(String id, String name, String city, List<Screen> screens) {

    public Cinema {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(city, "city");
        screens = List.copyOf(screens);
    }

    public Optional<Screen> screen(String screenId) {
        return screens.stream().filter(s -> s.id().equals(screenId)).findFirst();
    }
}
