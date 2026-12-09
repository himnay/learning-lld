package com.lld.ecommerce.events;

import com.lld.ecommerce.model.Money;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Facts the order side publishes through the outbox. Each carries what its consumers need (event-carried state), so
 * that no consumer has to call back into the order service. In production each would be versioned JSON in a schema
 * registry; here they are records, and consumers switch over the sealed type.
 */
public sealed interface DomainEvent {

    String customerId();

    record OrderPlaced(String orderId, String customerId, Map<String, Integer> units, Money total, List<String> parcels)
            implements DomainEvent {
        public OrderPlaced {
            units = ordered(units);
            parcels = List.copyOf(parcels);
        }
    }

    /** Units cancelled before shipping: by the customer, or by the shop when they could not be found anywhere. */
    record LinesCancelled(String orderId, String customerId, Map<String, Integer> units, Money value, boolean wholeOrder,
                          boolean byShop) implements DomainEvent {
        public LinesCancelled {
            units = ordered(units);
        }
    }

    /** Units the picker could not find now come from other warehouses, in new parcels. */
    record ItemsRerouted(String orderId, String customerId, String sku, int quantity, String from, List<String> parcels)
            implements DomainEvent {
        public ItemsRerouted {
            parcels = List.copyOf(parcels);
        }
    }

    record ShipmentShipped(String orderId, String customerId, String shipmentId, String warehouse, Money amount,
                           String authorizationId, String tracking) implements DomainEvent {
    }

    record ShipmentDelivered(String orderId, String customerId, String shipmentId) implements DomainEvent {
    }

    /** Nothing more will be shipped, so what is left of the card hold can be released. */
    record PaymentHoldReleased(String orderId, String customerId, String authorizationId) implements DomainEvent {
    }

    record PaymentCaptured(String orderId, String customerId, String shipmentId, Money amount) implements DomainEvent {
    }

    record PaymentFailed(String orderId, String customerId, String shipmentId, Money amount, String reason)
            implements DomainEvent {
    }

    record ReturnRequested(String orderId, String customerId, String returnId, String sku, int quantity)
            implements DomainEvent {
    }

    /** The items are back. {@code value} is what they cost; how much of it goes back on the card is the payment side's call. */
    record ReturnReceived(String orderId, String customerId, String returnId, String sku, int quantity, boolean restocked,
                          Money value, String authorizationId) implements DomainEvent {
    }

    /** {@code amount} went back on the card; {@code forgiven} was never charged (the capture failed), so it is no longer owed. */
    record RefundIssued(String orderId, String customerId, String returnId, Money amount, Money forgiven)
            implements DomainEvent {
    }

    /** A checkout failed after the shopper stopped waiting for it (it was pending, or the recovery job finished it). */
    record CheckoutFailed(String checkoutId, String customerId, String reason) implements DomainEvent {
    }

    private static Map<String, Integer> ordered(Map<String, Integer> units) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(units));
    }
}
