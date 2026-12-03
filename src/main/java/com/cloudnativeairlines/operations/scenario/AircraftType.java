package com.cloudnativeairlines.operations.scenario;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A purchasable aircraft model: its range limits the legs it can be assigned. */
@Entity
@Table(name = "aircraft_type")
public class AircraftType {

    @Id
    private String id;

    @Column(nullable = false)
    private String manufacturer;

    @Column(nullable = false)
    private String model;

    @Column(name = "range_nm", nullable = false)
    private int rangeNm;

    @Column(nullable = false)
    private int seats;

    @Column(name = "delivery_airport_code", nullable = false)
    private String deliveryAirportCode;

    protected AircraftType() {
    }

    public String getId() {
        return id;
    }

    public String getManufacturer() {
        return manufacturer;
    }

    public String getModel() {
        return model;
    }

    public int getRangeNm() {
        return rangeNm;
    }

    public int getSeats() {
        return seats;
    }

    public String getDeliveryAirportCode() {
        return deliveryAirportCode;
    }
}
