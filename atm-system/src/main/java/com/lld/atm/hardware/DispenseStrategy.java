package com.lld.atm.hardware;

import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;

/** Chooses which notes make up an amount, given how many notes each cassette holds. */
public interface DispenseStrategy {

    /**
     * Notes per denomination (largest first) adding up to {@code amount}, using at most the loaded notes and
     * at most {@code maxNotes} in total; empty if no such combination exists or this strategy cannot find one.
     */
    Optional<Map<Integer, Integer>> plan(int amount, NavigableMap<Integer, Integer> loaded, int maxNotes);
}
