package com.lld.fooddelivery.catalog;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.geo.GridIndex;
import com.lld.fooddelivery.geo.TravelEstimator;
import com.lld.fooddelivery.model.MenuItem;
import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.model.OpeningHours;
import com.lld.fooddelivery.model.Restaurant;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Restaurants and dishes, with a spatial index for "who delivers here?". */
public final class RestaurantCatalog {

    /** No restaurant delivers further than this, so a search never needs a wider radius. */
    public static final double MAX_DELIVERY_RADIUS_KM = 15;

    private final Map<String, Restaurant> restaurants = new ConcurrentHashMap<>();
    private final Map<String, MenuItem> items = new ConcurrentHashMap<>();
    private final GridIndex index = new GridIndex(0.05); // about 5.5 km cells: restaurants are static and dense
    private final AtomicLong restaurantIds = new AtomicLong();
    private final AtomicLong itemIds = new AtomicLong();

    public Restaurant addRestaurant(String name, GeoPoint location, Set<String> cuisines, OpeningHours hours,
                                    Duration prepTime, double deliveryRadiusKm) {
        if (deliveryRadiusKm <= 0 || deliveryRadiusKm > MAX_DELIVERY_RADIUS_KM) {
            throw new FoodDeliveryException("Delivery radius must be between 0 and " + MAX_DELIVERY_RADIUS_KM + " km");
        }
        Restaurant restaurant = new Restaurant("r" + restaurantIds.incrementAndGet(), name, location, cuisines, hours,
                prepTime, deliveryRadiusKm);
        restaurants.put(restaurant.id(), restaurant);
        index.put(restaurant.id(), location);
        return restaurant;
    }

    public MenuItem addItem(String restaurantId, String name, Money price, Integer dailyStock) {
        Restaurant restaurant = restaurant(restaurantId);
        MenuItem item = new MenuItem("i" + itemIds.incrementAndGet(), restaurantId, name, price, dailyStock);
        restaurant.addItem(item);
        items.put(item.id(), item);
        return item;
    }

    public Restaurant restaurant(String id) {
        Restaurant restaurant = restaurants.get(id);
        if (restaurant == null) {
            throw new FoodDeliveryException("Unknown restaurant " + id);
        }
        return restaurant;
    }

    public MenuItem item(String id) {
        MenuItem item = items.get(id);
        if (item == null) {
            throw new FoodDeliveryException("Unknown menu item " + id);
        }
        return item;
    }

    /**
     * Restaurants that are taking orders now and deliver to {@code at}, optionally of one cuisine, sorted by
     * estimated delivery time (kitchen time plus riding time), then rating, then name.
     */
    public List<RestaurantResult> search(GeoPoint at, String cuisine, Instant now, TravelEstimator travel) {
        String wanted = cuisine == null ? null : cuisine.toLowerCase(Locale.ROOT);
        return index.within(at, MAX_DELIVERY_RADIUS_KM).stream()
                .map(hit -> restaurants.get(hit.id()))
                .filter(r -> r.deliversTo(at) && r.acceptsOrdersAt(now))
                .filter(r -> wanted == null || r.cuisines().contains(wanted))
                .map(r -> new RestaurantResult(r.id(), r.name(), r.location().distanceKm(at),
                        r.prepTime().plus(travel.travelTime(r.location(), at)), r.rating().average()))
                .sorted(Comparator.comparing(RestaurantResult::estimatedDelivery)
                        .thenComparing(Comparator.comparingDouble(RestaurantResult::rating).reversed())
                        .thenComparing(RestaurantResult::name))
                .toList();
    }
}
