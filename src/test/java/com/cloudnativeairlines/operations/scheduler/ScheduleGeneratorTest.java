package com.cloudnativeairlines.operations.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.FlightTemplate;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.Rotation;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScheduleGeneratorTest {

    private static final Instant START = Instant.parse("2026-10-06T14:00:00Z"); // 09:00 in Chicago
    private static final Duration TURN = Duration.ofMinutes(60);
    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    private static Rotation rotation(String out, String back, LocalTime at, int block) {
        return new Rotation(
                new FlightTemplate(out, "RST-MSP", "RST", "MSP", block, 100),
                back == null ? null : new FlightTemplate(back, "MSP-RST", "MSP", "RST", block, 90),
                at, CHICAGO);
    }

    private static final List<Rotation> TIMETABLE = List.of(
            rotation("CNA100", "CNA101", LocalTime.of(8, 30), 40),
            rotation("CNA102", "CNA103", LocalTime.of(13, 30), 40));

    private static List<FlightInstance> generate(int days) {
        return ScheduleGenerator.generate("r", START, START.plus(Duration.ofDays(days)), TIMETABLE, TURN);
    }

    @Test
    void repeatsEveryRotationDaily() {
        List<FlightInstance> instances = generate(3);
        assertThat(instances.stream().filter(i -> i.getFlightNumber().equals("CNA102")).count()).isEqualTo(3);
        assertThat(instances.stream().filter(i -> i.getFlightNumber().equals("CNA103")).count()).isEqualTo(3);
    }

    @Test
    void usesTheOriginsLocalTime() {
        FlightInstance first = generate(1).get(0);
        // 13:30 in Chicago (CDT, UTC-5) is 18:30Z.
        assertThat(first.getFlightNumber()).isEqualTo("CNA102");
        assertThat(first.getScheduledDeparture()).isEqualTo(Instant.parse("2026-10-06T18:30:00Z"));
    }

    @Test
    void skipsRotationsThatLeaveBeforeTheRunStarts() {
        // 08:30 local on day one (13:30Z) is before the 14:00Z start; its return goes too.
        List<FlightInstance> instances = generate(1);
        assertThat(instances).extracting(FlightInstance::getFlightNumber)
                .containsExactly("CNA102", "CNA103", "CNA100", "CNA101");
        assertThat(instances).allSatisfy(i -> assertThat(i.getScheduledArrival()).isAfter(START));
    }

    @Test
    void theReturnLeavesOneTurnaroundAfterTheOutboundLands() {
        FlightInstance out = generate(1).get(0);
        FlightInstance back = generate(1).get(1);
        assertThat(out.getFlightNumber()).isEqualTo("CNA102");
        assertThat(back.getFlightNumber()).isEqualTo("CNA103");
        assertThat(back.getScheduledDeparture()).isEqualTo(out.getScheduledArrival().plus(TURN));
        assertThat(back.getOriginCode()).isEqualTo(out.getDestinationCode());
    }

    @Test
    void anOutboundAndItsReturnShareARotationId() {
        List<FlightInstance> instances = generate(1);
        FlightInstance out = instances.get(0);
        FlightInstance back = instances.get(1);
        assertThat(out.getRotationId()).isEqualTo(out.getId());
        assertThat(back.getRotationId()).isEqualTo(out.getId());
        assertThat(instances.get(2).getRotationId()).isNotEqualTo(out.getRotationId());
    }

    @Test
    void neverStartsARotationAtOrAfterTheHorizon() {
        Instant end = START.plus(Duration.ofDays(7));
        List<FlightInstance> instances = ScheduleGenerator.generate("r", START, end, TIMETABLE, TURN);
        assertThat(instances).filteredOn(i -> i.getOriginCode().equals("RST"))
                .allSatisfy(i -> assertThat(i.getScheduledDeparture()).isBefore(end));
    }

    @Test
    void flightsCarryTheirDemandAndStartUnassigned() {
        FlightInstance first = generate(1).get(0);
        assertThat(first.getDemandPassengers()).isEqualTo(100);
        assertThat(first.getAircraftId()).isNull();
        assertThat(first.getStatus()).isEqualTo("unassigned");
        assertThat(first.getSeats()).isNull();
        assertThat(first.getUnservedPassengers()).isEqualTo(100);
    }

    @Test
    void ordersByDepartureWithUniqueIds() {
        List<FlightInstance> instances = generate(7);
        assertThat(instances).isSortedAccordingTo(
                (a, b) -> a.getScheduledDeparture().compareTo(b.getScheduledDeparture()));
        assertThat(instances.stream().map(FlightInstance::getId).distinct().count()).isEqualTo(instances.size());
        assertThat(instances.get(0).getId()).isEqualTo("r-0000");
    }

    @Test
    void emptyTimetableYieldsNoInstances() {
        assertThat(ScheduleGenerator.generate("r", START, START.plus(Duration.ofDays(7)), List.of(), TURN)).isEmpty();
    }
}
