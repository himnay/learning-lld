package com.lld.hotel.pricing;

import com.lld.hotel.model.RoomType;

import java.time.LocalDate;

/** What a pricing rule may look at for one night of a stay. */
public record NightContext(RoomType type, LocalDate night, double occupancy, int stayNights) { }
