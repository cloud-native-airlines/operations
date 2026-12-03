package com.cloudnativeairlines.operations.scenario;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "route")
public class Route {

    @Id
    private String id;

    @Column(name = "origin_code", nullable = false)
    private String originCode;

    @Column(name = "destination_code", nullable = false)
    private String destinationCode;

    @Column(name = "block_minutes", nullable = false)
    private int blockMinutes;

    @Column(name = "daily_demand", nullable = false)
    private int dailyDemand;

    @Column(name = "flight_number_base")
    private Integer flightNumberBase;

    @Column(name = "offset_minutes", nullable = false)
    private int offsetMinutes;

    @Column(name = "return_route_id")
    private String returnRouteId;

    protected Route() {
    }

    public String getId() {
        return id;
    }

    public String getOriginCode() {
        return originCode;
    }

    public String getDestinationCode() {
        return destinationCode;
    }

    public int getBlockMinutes() {
        return blockMinutes;
    }

    /** Passengers per day who want to fly this route (one direction). */
    public int getDailyDemand() {
        return dailyDemand;
    }

    public Integer getFlightNumberBase() {
        return flightNumberBase;
    }

    public int getOffsetMinutes() {
        return offsetMinutes;
    }

    /** Set on the outbound route of a pair: the route flown back. */
    public String getReturnRouteId() {
        return returnRouteId;
    }
}
