package com.lld.ecommerce.payment;

import com.lld.ecommerce.events.DomainEvent.PaymentHoldReleased;
import com.lld.ecommerce.events.DomainEvent.ReturnReceived;
import com.lld.ecommerce.events.DomainEvent.ShipmentShipped;
import com.lld.ecommerce.events.EventHandler;
import com.lld.ecommerce.events.OutboxEvent;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.OrderService;

/**
 * Moves money when the order side says so: captures when a parcel ships, releases the rest of the hold when nothing
 * more will ship, refunds when a return arrives. Only what was charged is refunded: units whose capture failed are
 * forgiven instead, and since events come in order, the capture's outcome is always known by then.
 * <p>
 * Each call to the provider uses a key derived from the event, so an event delivered twice still moves money once.
 * If the provider does not answer, this throws, and the relay delivers the event again later, in order: the release
 * of a hold never overtakes the capture before it.
 */
public final class PaymentHandler implements EventHandler {

    private final PaymentGateway gateway;
    private final OrderService orders;

    public PaymentHandler(PaymentGateway gateway, OrderService orders) {
        this.gateway = gateway;
        this.orders = orders;
    }

    @Override
    public void handle(OutboxEvent event) {
        switch (event.payload()) {
            case ShipmentShipped shipped -> {
                Capture capture = gateway.capture("capture-" + shipped.shipmentId(), shipped.authorizationId(), shipped.amount());
                if (capture.succeeded()) {
                    orders.recordCapture(shipped.orderId(), shipped.shipmentId(), capture.id());
                } else {
                    orders.recordCaptureFailure(shipped.orderId(), shipped.shipmentId(), capture.reason());
                }
            }
            case PaymentHoldReleased released -> gateway.voidAuthorization("void-" + released.orderId(), released.authorizationId());
            case ReturnReceived received -> {
                Money refund = orders.refundDue(received.orderId(), received.returnId());
                if (refund.isPositive()) {
                    gateway.refund("refund-" + received.returnId(), received.authorizationId(), refund);
                }
                orders.recordRefund(received.orderId(), received.returnId());
            }
            default -> {
            }
        }
    }
}
