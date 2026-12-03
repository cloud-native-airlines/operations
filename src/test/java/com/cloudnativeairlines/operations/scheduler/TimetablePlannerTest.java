package com.cloudnativeairlines.operations.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.Rotation;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.RouteSpec;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TimetablePlannerTest {

    private static final Duration TURN = Duration.ofMinutes(60);
    private static final LocalDate DAY = LocalDate.of(2026, 10, 6);
    private static final Map<String, ZoneId> ZONES = Map.of(
            "RST", ZoneId.of("America/Chicago"), "MSP", ZoneId.of("America/Chicago"),
            "SXM", ZoneId.of("America/Puerto_Rico"));

    private static List<Rotation> plan(List<RouteSpec> routes) {
        return TimetablePlanner.plan(routes, ZONES::get, DAY, 120, TURN);
    }

    private static RouteSpec route(String id, String from, String to, int demand, int base, String returns) {
        return new RouteSpec(id, from, to, 40, demand, base, 0, returns);
    }

    @Test
    void frequencyFollowsTheBusierDirection() {
        var routes = List.of(route("RST-MSP", "RST", "MSP", 330, 100, "MSP-RST"),
                route("MSP-RST", "MSP", "RST", 100, 101, null));
        assertThat(plan(routes)).hasSize(3); // round(330 / 120)
        assertThat(TimetablePlanner.frequencies(routes, 120)).containsEntry("RST-MSP", 3).containsEntry("MSP-RST", 3);
    }

    @Test
    void everyRouteGetsAtLeastOneFlight() {
        var routes = List.of(route("RST-MSP", "RST", "MSP", 10, 100, "MSP-RST"),
                route("MSP-RST", "MSP", "RST", 10, 101, null));
        assertThat(plan(routes)).hasSize(1);
    }

    @Test
    void flightNumbersPairEvenOutboundWithOddReturn() {
        var routes = List.of(route("RST-MSP", "RST", "MSP", 330, 100, "MSP-RST"),
                route("MSP-RST", "MSP", "RST", 330, 101, null));
        var rotations = plan(routes);
        assertThat(rotations).extracting(r -> r.outbound().flightNumber())
                .containsExactly("CNA100", "CNA102", "CNA104");
        assertThat(rotations).extracting(r -> r.inbound().flightNumber())
                .containsExactly("CNA101", "CNA103", "CNA105");
    }

    @Test
    void departuresAreSpreadAcrossTheLocalDayInOrder() {
        var routes = List.of(route("RST-MSP", "RST", "MSP", 330, 100, "MSP-RST"),
                route("MSP-RST", "MSP", "RST", 330, 101, null));
        var times = plan(routes).stream().map(Rotation::departureLocal).toList();
        assertThat(times).isSorted();
        assertThat(times.get(0)).isAfterOrEqualTo(java.time.LocalTime.of(6, 0));
        assertThat(times.get(times.size() - 1)).isBefore(java.time.LocalTime.of(21, 0));
    }

    @Test
    void routeOffsetsShiftDeparturesLater() {
        var base = plan(List.of(route("A-B", "RST", "MSP", 120, 100, "B-A"), route("B-A", "MSP", "RST", 120, 101, null)));
        var shifted = plan(List.of(
                new RouteSpec("A-B", "RST", "MSP", 40, 120, 100, 30, "B-A"),
                route("B-A", "MSP", "RST", 120, 101, null)));
        assertThat(shifted.get(0).departureLocal()).isEqualTo(base.get(0).departureLocal().plusMinutes(30));
    }

    @Test
    void aFlightsDemandsSumToTheRoutesDailyDemand() {
        var routes = List.of(route("RST-MSP", "RST", "MSP", 330, 100, "MSP-RST"),
                route("MSP-RST", "MSP", "RST", 260, 101, null));
        var rotations = plan(routes);
        assertThat(rotations.stream().mapToInt(r -> r.outbound().demand()).sum()).isBetween(329, 331);
        assertThat(rotations.stream().mapToInt(r -> r.inbound().demand()).sum()).isBetween(259, 261);
    }

    @Test
    void peakHoursCarryMoreThanTheMiddleOfTheDay() {
        // Four rotations: 07:xx (peak), ~11, ~15, 18:xx (peak).
        var rotations = plan(List.of(route("RST-MSP", "RST", "MSP", 480, 100, "MSP-RST"),
                route("MSP-RST", "MSP", "RST", 480, 101, null)));
        assertThat(rotations).hasSize(4);
        assertThat(rotations.get(0).outbound().demand()).isGreaterThan(rotations.get(1).outbound().demand());
    }

    @Test
    void departuresAreInTheOriginsLocalTime() {
        // Same local time at the origin, regardless of timezone.
        var rotations = plan(List.of(route("SXM-MSP", "SXM", "MSP", 120, 200, null)));
        assertThat(rotations).hasSize(1);
        assertThat(rotations.get(0).zone()).isEqualTo(ZoneId.of("America/Puerto_Rico"));
        assertThat(rotations.get(0).inbound()).isNull();
    }

    @Test
    void standaloneRoutesGetOneWayFlights() {
        var rotations = plan(List.of(route("RST-MSP", "RST", "MSP", 240, 100, null)));
        assertThat(rotations).hasSize(2);
        assertThat(rotations).allSatisfy(r -> assertThat(r.inbound()).isNull());
    }
}
