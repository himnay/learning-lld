package com.lld.ecommerce.events;

import com.lld.ecommerce.events.DomainEvent.CheckoutFailed;
import com.lld.ecommerce.events.DomainEvent.ItemsRerouted;
import com.lld.ecommerce.events.DomainEvent.LinesCancelled;
import com.lld.ecommerce.events.DomainEvent.OrderPlaced;
import com.lld.ecommerce.events.DomainEvent.PaymentCaptured;
import com.lld.ecommerce.events.DomainEvent.PaymentFailed;
import com.lld.ecommerce.events.DomainEvent.RefundIssued;
import com.lld.ecommerce.events.DomainEvent.ReturnReceived;
import com.lld.ecommerce.events.DomainEvent.ReturnRequested;
import com.lld.ecommerce.events.DomainEvent.ShipmentDelivered;
import com.lld.ecommerce.events.DomainEvent.ShipmentShipped;

import java.util.Map;
import java.util.stream.Collectors;

/** Tells customers what happened to their orders. Runs behind an inbox, so nobody gets the same message twice. */
public final class NotificationHandler implements EventHandler {

    private final Notifier notifier;

    public NotificationHandler(Notifier notifier) {
        this.notifier = notifier;
    }

    @Override
    public void handle(OutboxEvent event) {
        DomainEvent payload = event.payload();
        String message = switch (payload) {
            case OrderPlaced placed -> "Order " + placed.orderId() + " is placed: "
                    + count(placed.units().values().stream().mapToInt(Integer::intValue).sum(), "item") + ", "
                    + placed.total() + ", in " + count(placed.parcels().size(), "parcel");
            case LinesCancelled cancelled when cancelled.byShop() -> "Sorry: we could not find " + describe(cancelled.units())
                    + " for order " + cancelled.orderId() + ", so it was cancelled and you will not be charged for it";
            case LinesCancelled cancelled -> cancelled.wholeOrder()
                    ? "Order " + cancelled.orderId() + " is cancelled; the hold on your card will be released"
                    : "Cancelled from order " + cancelled.orderId() + ": " + describe(cancelled.units());
            case ItemsRerouted rerouted -> rerouted.quantity() + " x " + rerouted.sku() + " could not be found in "
                    + rerouted.from() + "; " + (rerouted.quantity() == 1 ? "it" : "they") + " now come"
                    + (rerouted.quantity() == 1 ? "s" : "") + " in parcel " + String.join(" and ", rerouted.parcels());
            case ShipmentShipped shipped -> "Parcel " + shipped.shipmentId() + " has shipped from " + shipped.warehouse()
                    + " (tracking " + shipped.tracking() + ")";
            case ShipmentDelivered delivered -> "Parcel " + delivered.shipmentId() + " was delivered";
            case PaymentCaptured captured -> "You were charged " + captured.amount() + " for parcel " + captured.shipmentId();
            case PaymentFailed failed -> "We could not charge " + failed.amount() + " for parcel " + failed.shipmentId()
                    + " (" + failed.reason() + "); please update your card";
            case ReturnRequested requested -> "Return " + requested.returnId() + " is open for " + requested.quantity()
                    + " x " + requested.sku();
            case ReturnReceived received -> "We received return " + received.returnId();
            case RefundIssued refunded when !refunded.forgiven().isPositive() -> "Refunded " + refunded.amount()
                    + " for return " + refunded.returnId();
            case RefundIssued refunded when !refunded.amount().isPositive() -> "Return " + refunded.returnId()
                    + " is settled: " + refunded.forgiven() + " is taken off what you owe";
            case RefundIssued refunded -> "Refunded " + refunded.amount() + " for return " + refunded.returnId() + ", and "
                    + refunded.forgiven() + " is taken off what you owe";
            case CheckoutFailed failed -> "Your checkout " + failed.checkoutId() + " did not go through: " + failed.reason();
            default -> null;
        };
        if (message != null) {
            notifier.send(payload.customerId(), message);
        }
    }

    private static String describe(Map<String, Integer> units) {
        return units.entrySet().stream().map(e -> e.getValue() + " x " + e.getKey()).collect(Collectors.joining(", "));
    }

    private static String count(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }
}
