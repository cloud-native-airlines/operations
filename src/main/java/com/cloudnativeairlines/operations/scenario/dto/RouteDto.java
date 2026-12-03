package com.cloudnativeairlines.operations.scenario.dto;

import com.cloudnativeairlines.operations.scenario.Route;

/** A route with its demand and how often it is flown. */
public record RouteDto(
        String id,
        String originCode,
        String destinationCode,
        int blockMinutes,
        int distanceNm,
        int dailyDemand,
        int flightsPerDay,
        String returnRouteId) {

    public static RouteDto from(Route route, int distanceNm, int flightsPerDay) {
        return new RouteDto(
                route.getId(),
                route.getOriginCode(),
                route.getDestinationCode(),
                route.getBlockMinutes(),
                distanceNm,
                route.getDailyDemand(),
                flightsPerDay,
                route.getReturnRouteId());
    }
}
