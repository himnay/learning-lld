package com.lld.ecommerce.order;

import com.lld.ecommerce.model.Money;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A parcel: the warehouse that sends it, its items, and once shipped the amount it charges. */
public record ShipmentView(String id, String orderId, String warehouseId, ShipmentStatus status, Map<String, Integer> items,
                           Money amount, String tracking, Instant deliveredAt, boolean captured, boolean captureFailed) {

    public ShipmentView {
        items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
    }
}
