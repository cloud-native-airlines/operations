package com.cloudnativeairlines.operations.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Leg;
import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Plane;
import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Trip;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AircraftAssignerTest {

    private static final Instant T0 = Instant.parse("2026-01-01T12:00:00Z");
    private static final Duration TURN = Duration.ofMinutes(60);

    /** A leg departing {@code depMin} minutes after T0 and flying {@code blockMin}. */
    private static Leg leg(String id, String from, String to, int depMin, int blockMin, double nm, int demand) {
        Instant dep = T0.plus(Duration.ofMinutes(depMin));
        return new Leg(id, from, to, dep, dep.plus(Duration.ofMinutes(blockMin)), nm, demand);
    }

    private static Leg leg(String id, String from, String to, int depMin, int blockMin, double nm) {
        return leg(id, from, to, depMin, blockMin, nm, 100);
    }

    private static Plane plane(String id, int range, int seats, String home) {
        return new Plane(id, range, seats, home);
    }

    private static Map<String, List<Leg>> none() {
        return Map.of();
    }

    private static Map<String, String> assign(List<Trip> trips, List<Plane> fleet) {
        return AircraftAssigner.assign(trips, fleet, none(), TURN);
    }

    @Test
    void assignsAnAircraftThatStartsAtTheOrigin() {
        var fleet = List.of(plane("A", 3000, 150, "MSP"), plane("B", 3000, 150, "RST"));
        var result = assign(List.of(Trip.of(leg("f1", "RST", "MSP", 0, 40, 66))), fleet);
        assertThat(result).containsEntry("f1", "B");
    }

    @Test
    void skipsAircraftWithoutTheRange() {
        var fleet = List.of(plane("short", 1400, 150, "MSP"), plane("long", 3300, 150, "MSP"));
        var result = assign(List.of(Trip.of(leg("f1", "MSP", "SXM", 0, 300, 2206))), fleet);
        assertThat(result).containsEntry("f1", "long");
    }

    @Test
    void leavesAFlightUnassignedWhenNothingIsCapable() {
        var fleet = List.of(plane("short", 1400, 150, "MSP"));
        var result = assign(List.of(Trip.of(leg("f1", "MSP", "SXM", 0, 300, 2206))), fleet);
        assertThat(result).isEmpty();
    }

    @Test
    void leavesAFlightUnassignedWhenNoAircraftIsAtTheOrigin() {
        var fleet = List.of(plane("A", 3000, 150, "MSP"));
        var result = assign(List.of(Trip.of(leg("f1", "SEA", "DEN", 0, 150, 900))), fleet);
        assertThat(result).isEmpty();
    }

    @Test
    void anAircraftThatWillArriveInTimeIsAvailable() {
        // A lands at MSP at +40 and is ready again at +100.
        var fleet = List.of(plane("A", 3000, 150, "RST"));
        var result = assign(List.of(
                Trip.of(leg("f1", "RST", "MSP", 0, 40, 66)),
                Trip.of(leg("f2", "MSP", "RST", 100, 40, 66))), fleet);
        assertThat(result).containsEntry("f1", "A").containsEntry("f2", "A");
    }

    @Test
    void anAircraftStillInTurnaroundIsNotAvailable() {
        var fleet = List.of(plane("A", 3000, 150, "RST"));
        var result = assign(List.of(
                Trip.of(leg("f1", "RST", "MSP", 0, 40, 66)),
                Trip.of(leg("f2", "MSP", "RST", 99, 40, 66))), fleet);
        assertThat(result).containsEntry("f1", "A").doesNotContainKey("f2");
    }

    @Test
    void anAircraftCannotFlyTwoTripsAtOnce() {
        var fleet = List.of(plane("A", 3000, 150, "RST"), plane("B", 3000, 150, "RST"));
        var result = assign(List.of(
                Trip.of(leg("f1", "RST", "MSP", 0, 40, 66)),
                Trip.of(leg("f2", "RST", "DEN", 0, 125, 595))), fleet);
        assertThat(result.values()).containsExactlyInAnyOrder("A", "B");
    }

    @Test
    void anAircraftMustBeWhereItLastLanded() {
        // A flew RST->MSP, so it can't then take a flight out of DEN.
        var fleet = List.of(plane("A", 3000, 150, "RST"));
        var result = assign(List.of(
                Trip.of(leg("f1", "RST", "MSP", 0, 40, 66)),
                Trip.of(leg("f2", "DEN", "RST", 300, 125, 595))), fleet);
        assertThat(result).containsEntry("f1", "A").doesNotContainKey("f2");
    }

    // ---- rotations

    @Test
    void aRotationIsFlownBothWaysByTheSameAircraft() {
        var fleet = List.of(plane("A", 3000, 150, "RST"), plane("B", 3000, 150, "RST"));
        var trip = Trip.of(leg("out", "RST", "MSP", 0, 40, 66), leg("back", "MSP", "RST", 100, 40, 66));
        var result = assign(List.of(trip), fleet);
        assertThat(result).containsEntry("out", "A").containsEntry("back", "A");
    }

    @Test
    void aRotationThatDoesNotChainIsNeverAssigned() {
        var fleet = List.of(plane("A", 3000, 150, "RST"));
        // The return leaves before the aircraft is out of its turnaround.
        var trip = Trip.of(leg("out", "RST", "MSP", 0, 40, 66), leg("back", "MSP", "RST", 60, 40, 66));
        assertThat(assign(List.of(trip), fleet)).isEmpty();
    }

    @Test
    void aRotationNeedsRangeForItsLongestLeg() {
        var fleet = List.of(plane("short", 1400, 150, "JFK"), plane("long", 4000, 196, "JFK"));
        var trip = Trip.of(leg("out", "JFK", "SXM", 0, 220, 1465), leg("back", "SXM", "JFK", 280, 220, 1465));
        assertThat(assign(List.of(trip), fleet)).containsEntry("out", "long").containsEntry("back", "long");
    }

    @Test
    void anAircraftReturnsToItsBaseSoItCanFlyTheNextRotationFromThere() {
        var fleet = List.of(plane("A", 3000, 150, "RST"));
        var morning = Trip.of(leg("m-out", "RST", "MSP", 0, 40, 66), leg("m-back", "MSP", "RST", 100, 40, 66));
        var evening = Trip.of(leg("e-out", "RST", "MSP", 400, 40, 66), leg("e-back", "MSP", "RST", 500, 40, 66));
        var result = assign(List.of(morning, evening), fleet);
        assertThat(result.values()).containsOnly("A").hasSize(4);
    }

    // ---- sizing to passengers

    @Test
    void prefersTheSmallestAircraftThatCarriesEveryone() {
        var fleet = List.of(plane("big", 7000, 290, "RST"), plane("mid", 3000, 150, "RST"),
                plane("small", 1400, 110, "RST"));
        var result = assign(List.of(Trip.of(leg("f1", "RST", "MSP", 0, 40, 66, 140))), fleet);
        assertThat(result).containsEntry("f1", "mid");
    }

    @Test
    void whenNothingIsBigEnoughTheLargestWinsToLeaveFewestBehind() {
        var fleet = List.of(plane("small", 3000, 110, "RST"), plane("mid", 3000, 150, "RST"));
        var result = assign(List.of(Trip.of(leg("f1", "RST", "MSP", 0, 40, 66, 300))), fleet);
        assertThat(result).containsEntry("f1", "mid");
    }

    @Test
    void aRotationIsSizedForItsBusierLeg() {
        var fleet = List.of(plane("small", 3000, 110, "RST"), plane("mid", 3000, 150, "RST"));
        var trip = Trip.of(leg("out", "RST", "MSP", 0, 40, 66, 80), leg("back", "MSP", "RST", 100, 40, 66, 140));
        assertThat(assign(List.of(trip), fleet)).containsEntry("out", "mid");
    }

    @Test
    void prefersTheAircraftIdleLongestWhenSizesTie() {
        var fleet = List.of(plane("A", 3000, 150, "RST"), plane("B", 3000, 150, "MSP"));
        var earlier = leg("done", "RST", "MSP", -300, 40, 66);
        // A flew into MSP before; B has been sitting there since the run began.
        var result = AircraftAssigner.assign(
                List.of(Trip.of(leg("f1", "MSP", "RST", 0, 40, 66))), fleet, Map.of("A", List.of(earlier)), TURN);
        assertThat(result).containsEntry("f1", "B");
    }

    @Test
    void breaksTiesByIdForDeterminism() {
        var fleet = List.of(plane("B", 3000, 150, "RST"), plane("A", 3000, 150, "RST"));
        var result = assign(List.of(Trip.of(leg("f1", "RST", "MSP", 0, 40, 66))), fleet);
        assertThat(result).containsEntry("f1", "A");
    }

    // ---- existing assignments

    @Test
    void respectsExistingAssignments() {
        var fleet = List.of(plane("A", 3000, 150, "RST"));
        var existing = Map.of("A", List.of(leg("old", "RST", "MSP", 0, 40, 66)));
        var result = AircraftAssigner.assign(
                List.of(Trip.of(leg("f1", "RST", "DEN", 10, 125, 595))), fleet, existing, TURN);
        assertThat(result).isEmpty();
    }

    @Test
    void doesNotStrandAnAircraftFromItsNextBookedFlight() {
        // A is booked MSP->RST at +300. Inserting RST->DEN at 0 would leave it at DEN.
        var fleet = List.of(plane("A", 3000, 150, "RST"));
        var existing = Map.of("A", List.of(leg("next", "MSP", "RST", 300, 40, 66)));
        var result = AircraftAssigner.assign(
                List.of(Trip.of(leg("f1", "RST", "DEN", 0, 125, 595))), fleet, existing, TURN);
        assertThat(result).isEmpty();
    }

    @Test
    void aNewlyBoughtAircraftTakesOverFlightsOutOfItsAirport() {
        var fleet = List.of(plane("old", 3000, 150, "RST"), plane("new", 3000, 150, "SEA"));
        var result = assign(List.of(Trip.of(leg("f1", "SEA", "DEN", 0, 150, 900))), fleet);
        assertThat(result).containsEntry("f1", "new");
    }
}
