package com.lld.notification.service;

import com.lld.notification.model.Delivery;

/** Observer for metrics, analytics and audit: called whenever a delivery reaches a new outcome. */
@FunctionalInterface
public interface DeliveryListener {

    void onUpdate(Delivery delivery);
}
