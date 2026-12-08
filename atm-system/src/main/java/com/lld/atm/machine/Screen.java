package com.lld.atm.machine;

import java.util.List;

/** What the customer sees after an action: a message and, for menus and statements, a list of lines. */
public record Screen(String message, List<String> lines) {

    public Screen {
        lines = List.copyOf(lines);
    }

    public static Screen of(String message) {
        return new Screen(message, List.of());
    }
}
