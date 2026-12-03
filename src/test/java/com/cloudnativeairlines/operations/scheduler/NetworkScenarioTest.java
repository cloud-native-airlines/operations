package com.cloudnativeairlines.operations.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Leg;
import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Plane;
import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Trip;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.RouteSpec;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The seeded network end to end (planner, generator, assigner) with the seeded
 * fleet: the airline starts a rotation short on SEA-MSP and JFK-SXM, and buying a
 * Boeing at SEA and an Airbus at JFK closes both gaps. Mirrors migrations V5/V6.
 */
class NetworkScenarioTest {

    private static final Instant START = Instant.parse("2026-10-06T14:00:00Z");
    private static final Duration TURN = Duration.ofMinutes(60);

    private record Ap(double lat, double lon, String zone) {
    }

    private static final Map<String, Ap> AIRPORTS = Map.of(
            "RST", new Ap(43.9083, -92.5, "America/Chicago"),
            "MSP", new Ap(44.8848, -93.2223, "America/Chicago"),
            "DEN", new Ap(39.8561, -104.6737, "America/Denver"),
            "SEA", new Ap(47.4502, -122.3088, "America/Los_Angeles"),
            "JFK", new Ap(40.6413, -73.7781, "America/New_York"),
            "SXM", new Ap(18.0410, -63.1089, "America/Puerto_Rico"));

    private static final List<RouteSpec> ROUTES = List.of(
            new RouteSpec("RST-MSP", "RST", "MSP", 40, 330, 100, 0, "MSP-RST"),
            new RouteSpec("MSP-RST", "MSP", "RST", 40, 330, 101, 0, null),
            new RouteSpec("MSP-SXM", "MSP", "SXM", 300, 150, 200, 20, "SXM-MSP"),
            new RouteSpec("SXM-MSP", "SXM", "MSP", 300, 150, 201, 0, null),
            new RouteSpec("RST-DEN", "RST", "DEN", 125, 240, 300, 30, "DEN-RST"),
            new RouteSpec("DEN-RST", "DEN", "RST", 125, 240, 301, 0, null),
            new RouteSpec("SEA-MSP", "SEA", "MSP", 190, 360, 400, 0, "MSP-SEA"),
            new RouteSpec("MSP-SEA", "MSP", "SEA", 190, 360, 401, 0, null),
            new RouteSpec("MSP-JFK", "MSP", "JFK", 145, 480, 500, 50, "JFK-MSP"),
            new RouteSpec("JFK-MSP", "JFK", "MSP", 145, 480, 501, 0, null),
            new RouteSpec("JFK-SXM", "JFK", "SXM", 220, 240, 600, 0, "SXM-JFK"),
            new RouteSpec("SXM-JFK", "SXM", "JFK", 220, 240, 601, 0, null));

    private static Plane b717(String id, String home) {
        return new Plane(id, 1430, 110, home);
    }

    private static final List<Plane> SEED = List.of(
            new Plane("N100CA", 3300, 150, "RST"), b717("N101CA", "RST"),
            new Plane("N102CA", 2935, 162, "MSP"), new Plane("N103CA", 3350, 141, "MSP"),
            new Plane("N105CA", 3550, 172, "MSP"),
            new Plane("N106CA", 2935, 162, "SEA"),
            new Plane("N107CA", 4000, 196, "JFK"), b717("N104CA", "JFK"));

    private static final Plane BOEING_AT_SEA = new Plane("N108CA", 2935, 162, "SEA");
    private static final Plane AIRBUS_AT_JFK = new Plane("N109CA", 3300, 150, "JFK");

    private record Result(List<FlightInstance> flights, Map<String, String> assignment, List<Plane> fleet) {
        int unassigned() {
            return (int) flights.stream().filter(f -> !assignment.containsKey(f.getId())).count();
        }

        double servedShare() {
            Map<String, Integer> seats = new HashMap<>();
            fleet.forEach(p -> seats.put(p.id(), p.seats()));
            double demand = 0;
            double booked = 0;
            for (FlightInstance f : flights) {
                demand += f.getDemandPassengers();
                String a = assignment.get(f.getId());
                if (a != null) {
                    booked += Math.min(f.getDemandPassengers(), seats.get(a));
                }
            }
            return booked / demand;
        }

        long unassignedOn(String origin, String destination) {
            return flights.stream().filter(f -> f.getOriginCode().equals(origin)
                    && f.getDestinationCode().equals(destination)
                    && !assignment.containsKey(f.getId())).count();
        }
    }

    private static Result run(List<Plane> fleet) {
        var rotations = TimetablePlanner.plan(ROUTES, code -> ZoneId.of(AIRPORTS.get(code).zone()),
                LocalDate.of(2026, 10, 6), 120, TURN);
        var flights = ScheduleGenerator.generate("r", START, START.plus(Duration.ofDays(7)), rotations, TURN);

        Map<String, List<Leg>> byRotation = new LinkedHashMap<>();
        for (FlightInstance f : flights) {
            Ap o = AIRPORTS.get(f.getOriginCode());
            Ap d = AIRPORTS.get(f.getDestinationCode());
            byRotation.computeIfAbsent(f.getRotationId(), k -> new ArrayList<>()).add(new Leg(
                    f.getId(), f.getOriginCode(), f.getDestinationCode(), f.getScheduledDeparture(),
                    f.getScheduledArrival(),
                    GreatCircle.distanceNm(o.lat(), o.lon(), d.lat(), d.lon()), f.getDemandPassengers()));
        }
        List<Trip> trips = byRotation.values().stream().map(Trip::new).toList();
        return new Result(flights, AircraftAssigner.assign(trips, fleet, Map.of(), TURN), fleet);
    }

    private static List<Plane> plus(Plane... extra) {
        List<Plane> fleet = new ArrayList<>(SEED);
        fleet.addAll(List.of(extra));
        return fleet;
    }

    @Test
    void theSeedFleetServesMostButNotAllDemand() {
        Result r = run(SEED);
        assertThat(r.servedShare()).isBetween(0.80, 0.97);
        assertThat(r.unassigned()).isPositive();
    }

    @Test
    void theSeedFleetIsShortOnSeattleAndJfkSxm() {
        Result r = run(SEED);
        assertThat(r.unassignedOn("SEA", "MSP")).isPositive();
        assertThat(r.unassignedOn("JFK", "SXM")).isPositive();
        // ...and fully covers the core Minnesota network.
        assertThat(r.unassignedOn("RST", "MSP")).isZero();
        assertThat(r.unassignedOn("MSP", "SXM")).isZero();
        assertThat(r.unassignedOn("MSP", "JFK")).isZero();
        assertThat(r.unassignedOn("RST", "DEN")).isZero();
    }

    @Test
    void aBoeingAtSeattleClosesTheSeattleGap() {
        Result r = run(plus(BOEING_AT_SEA));
        assertThat(r.unassignedOn("SEA", "MSP")).isZero();
        assertThat(r.unassignedOn("JFK", "SXM")).isPositive();
    }

    @Test
    void anAirbusAtJfkClosesTheSxmGap() {
        Result r = run(plus(AIRBUS_AT_JFK));
        assertThat(r.unassignedOn("JFK", "SXM")).isZero();
        assertThat(r.unassignedOn("SEA", "MSP")).isPositive();
    }

    @Test
    void buyingBothServesEveryone() {
        Result r = run(plus(BOEING_AT_SEA, AIRBUS_AT_JFK));
        assertThat(r.unassigned()).isZero();
        assertThat(r.servedShare()).isGreaterThan(0.97);
    }

    @Test
    void aSeventeenSeventeenCannotFlyJfkSxm() {
        // The idle 717 at JFK is out of range for the Caribbean (1,465 nm vs 1,430).
        Result r = run(plus(BOEING_AT_SEA, AIRBUS_AT_JFK));
        assertThat(r.assignment().entrySet().stream()
                .filter(e -> e.getValue().equals("N104CA"))).isEmpty();
    }
}
