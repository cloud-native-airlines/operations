package com.cloudnativeairlines.operations.fleet;

import com.cloudnativeairlines.operations.scenario.Aircraft;
import com.cloudnativeairlines.operations.scenario.AircraftType;

/** An aircraft, its type's capabilities, and its current location for the resolved run and time. */
public record FleetAircraftDto(
        String id,
        String type,
        String manufacturer,
        String model,
        int rangeNm,
        int seats,
        String baseAirportCode,
        AircraftLocation location) {

    public static FleetAircraftDto of(Aircraft aircraft, AircraftType type, AircraftLocation location) {
        return new FleetAircraftDto(
                aircraft.getId(),
                aircraft.getType(),
                type.getManufacturer(),
                type.getModel(),
                type.getRangeNm(),
                type.getSeats(),
                aircraft.getBaseAirportCode(),
                location);
    }
}
