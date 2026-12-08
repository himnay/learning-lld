package com.lld.movieticket.service;

import com.lld.movieticket.model.Cinema;
import com.lld.movieticket.model.Movie;
import com.lld.movieticket.model.SeatCategory;
import com.lld.movieticket.model.Screen;
import com.lld.movieticket.model.Show;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Movies, cinemas and the show schedule. Read-heavy; writes are rare admin operations. */
public final class CatalogService {

    private final Map<String, Movie> movies = new ConcurrentHashMap<>();
    private final Map<String, Cinema> cinemas = new ConcurrentHashMap<>();
    private final Map<String, Show> shows = new ConcurrentHashMap<>();
    /** screenKey -> shows ordered by start time; guarded by {@code this}. */
    private final Map<String, NavigableMap<Instant, Show>> scheduleByScreen = new HashMap<>();
    private final Duration cleaningGap;

    public CatalogService(Duration cleaningGap) {
        this.cleaningGap = Objects.requireNonNull(cleaningGap, "cleaningGap");
    }

    public void addMovie(Movie movie) {
        movies.put(movie.id(), movie);
    }

    public void addCinema(Cinema cinema) {
        cinemas.put(cinema.id(), cinema);
    }

    /**
     * Rejects a show that overlaps another show on the same screen (including the cleaning gap).
     * Uses floor/ceiling lookups on a TreeMap: O(log n) instead of scanning the whole schedule.
     */
    public synchronized Show addShow(String showId, String movieId, String cinemaId, String screenId,
                                     Instant startTime, Map<SeatCategory, BigDecimal> prices) {
        if (shows.containsKey(showId)) {
            throw new IllegalArgumentException("Show " + showId + " already exists");
        }
        Movie movie = require(movies, movieId, "movie");
        Cinema cinema = require(cinemas, cinemaId, "cinema");
        Screen screen = cinema.screen(screenId)
                .orElseThrow(() -> new IllegalArgumentException("Screen " + screenId + " not in " + cinemaId));
        Show candidate = new Show(showId, movie, cinema, screen, startTime, prices);

        NavigableMap<Instant, Show> schedule =
                scheduleByScreen.computeIfAbsent(cinemaId + "/" + screenId, k -> new TreeMap<>());
        Map.Entry<Instant, Show> previous = schedule.floorEntry(startTime);
        if (previous != null && previous.getValue().endTime().plus(cleaningGap).isAfter(startTime)) {
            throw new IllegalArgumentException("Overlaps " + previous.getValue());
        }
        Map.Entry<Instant, Show> next = schedule.ceilingEntry(startTime);
        if (next != null && candidate.endTime().plus(cleaningGap).isAfter(next.getKey())) {
            throw new IllegalArgumentException("Overlaps " + next.getValue());
        }
        schedule.put(startTime, candidate);
        shows.put(showId, candidate);
        return candidate;
    }

    /** Shows of a movie in a city on a local date, earliest first. */
    public List<Show> searchShows(String city, String movieTitle, LocalDate date, ZoneId zone) {
        return shows.values().stream()
                .filter(s -> s.cinema().city().equalsIgnoreCase(city))
                .filter(s -> s.movie().title().equalsIgnoreCase(movieTitle))
                .filter(s -> s.startTime().atZone(zone).toLocalDate().equals(date))
                .sorted(Comparator.comparing(Show::startTime))
                .toList();
    }

    public Show show(String showId) {
        return require(shows, showId, "show");
    }

    private static <T> T require(Map<String, T> map, String id, String what) {
        T value = map.get(id);
        if (value == null) {
            throw new IllegalArgumentException("Unknown " + what + " " + id);
        }
        return value;
    }
}
