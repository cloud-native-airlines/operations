package com.cloudnativeairlines.operations.fleet;

import com.cloudnativeairlines.operations.scenario.AircraftType;

/** A purchasable aircraft model and where a new one is delivered. */
public record AircraftTypeDto(
        String id,
        String manufacturer,
        String model,
        int rangeNm,
        int seats,
        String deliveryAirportCode) {

    public static AircraftTypeDto from(AircraftType t) {
        return new AircraftTypeDto(t.getId(), t.getManufacturer(), t.getModel(), t.getRangeNm(),
                t.getSeats(), t.getDeliveryAirportCode());
    }
}
