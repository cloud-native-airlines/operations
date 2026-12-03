package com.cloudnativeairlines.operations.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chooses an aircraft for each open trip. A trip is one flight or a rotation (out
 * and back), assigned to a single aircraft as a unit. An aircraft can take a trip
 * when it
 *
 * <ul>
 *   <li>can fly the longest leg (its range is at least the leg length),
 *   <li>will be at the trip's origin by departure: its previous flight lands
 *       there and the turnaround has elapsed, or it has no earlier flight and
 *       starts the run there, and
 *   <li>is left connected to its following flight (if any): that flight departs
 *       from where the trip ends, with enough turnaround.
 * </ul>
 *
 * Trips are taken in departure order. Among the aircraft that fit, one whose seats
 * cover the trip's demand on every leg wins, the smallest such aircraft first (so
 * big aircraft aren't spent on thin trips). If none is big enough, the one that
 * leaves the fewest passengers behind wins. Ties go to whichever has been idle
 * longest, then the lowest id. A trip nothing fits stays unassigned. Pure and
 * DB-free so it can be unit-tested.
 */
public final class AircraftAssigner {

    private AircraftAssigner() {
    }

    /** An aircraft that can be assigned: its range, seats and where it starts the run. */
    public record Plane(String id, int rangeNm, int seats, String homeAirport) {
    }

    /** One flight's place in time and space, and the passengers wanting it. */
    public record Leg(String flightId, String origin, String destination, Instant departure,
            Instant arrival, double distanceNm, int demand) {
    }

    /** Flights flown back to back by one aircraft, in order. */
    public record Trip(List<Leg> legs) {
        public static Trip of(Leg... legs) {
            return new Trip(List.of(legs));
        }

        Leg first() {
            return legs.get(0);
        }

        Leg last() {
            return legs.get(legs.size() - 1);
        }
    }

    /**
     * @param open       trips that need an aircraft
     * @param fleet      every aircraft that may be assigned
     * @param assigned   flights already assigned, by aircraft id (any order)
     * @param turnaround minimum time an aircraft spends on the ground between flights
     * @return flight id to aircraft id, for every leg of each trip that found an aircraft
     */
    public static Map<String, String> assign(List<Trip> open, List<Plane> fleet,
            Map<String, List<Leg>> assigned, Duration turnaround) {
        Map<String, List<Leg>> timelines = new HashMap<>();
        for (Plane plane : fleet) {
            List<Leg> legs = new ArrayList<>(assigned.getOrDefault(plane.id(), List.of()));
            legs.sort(Comparator.comparing(Leg::departure));
            timelines.put(plane.id(), legs);
        }

        List<Trip> ordered = new ArrayList<>(open);
        ordered.sort(Comparator.comparing((Trip t) -> t.first().departure())
                .thenComparing(t -> t.first().flightId()));

        Map<String, String> result = new LinkedHashMap<>();
        for (Trip trip : ordered) {
            if (!connected(trip, turnaround)) {
                continue;
            }
            double longest = trip.legs().stream().mapToDouble(Leg::distanceNm).max().orElse(0);
            Plane best = null;
            Candidate bestKey = null;
            for (Plane plane : fleet) {
                if (plane.rangeNm() < longest) {
                    continue;
                }
                Instant ready = readyAt(timelines.get(plane.id()), plane.homeAirport(), trip, turnaround);
                if (ready == null) {
                    continue;
                }
                Candidate key = new Candidate(spill(plane, trip), plane.seats(), ready, plane.id());
                if (bestKey == null || key.compareTo(bestKey) < 0) {
                    best = plane;
                    bestKey = key;
                }
            }
            if (best != null) {
                List<Leg> timeline = timelines.get(best.id());
                for (Leg leg : trip.legs()) {
                    result.put(leg.flightId(), best.id());
                    timeline.add(leg);
                }
                timeline.sort(Comparator.comparing(Leg::departure));
            }
        }
        return result;
    }

    /** Passengers a plane would leave behind across the trip's legs. */
    private static int spill(Plane plane, Trip trip) {
        int spill = 0;
        for (Leg leg : trip.legs()) {
            spill += Math.max(0, leg.demand() - plane.seats());
        }
        return spill;
    }

    /** Ordering of candidate aircraft for one trip; smaller is better. */
    private record Candidate(int spill, int seats, Instant ready, String id) implements Comparable<Candidate> {
        @Override
        public int compareTo(Candidate o) {
            // Aircraft that carry everyone beat those that don't.
            if ((spill == 0) != (o.spill == 0)) {
                return spill == 0 ? -1 : 1;
            }
            if (spill == 0) {
                int bySeats = Integer.compare(seats, o.seats); // smallest big-enough aircraft
                if (bySeats != 0) {
                    return bySeats;
                }
            } else {
                int bySpill = Integer.compare(spill, o.spill); // fewest left behind
                if (bySpill != 0) {
                    return bySpill;
                }
            }
            int byReady = ready.compareTo(o.ready); // idle longest
            return byReady != 0 ? byReady : id.compareTo(o.id);
        }
    }

    /** A trip's own legs must chain: each starts where the last ended, after a turnaround. */
    private static boolean connected(Trip trip, Duration turnaround) {
        for (int i = 1; i < trip.legs().size(); i++) {
            Leg a = trip.legs().get(i - 1);
            Leg b = trip.legs().get(i);
            if (!a.destination().equals(b.origin()) || a.arrival().plus(turnaround).isAfter(b.departure())) {
                return false;
            }
        }
        return true;
    }

    /**
     * When the aircraft is free to start {@code trip} ({@link Instant#MIN} if it has
     * been idle since the run began), or null if the trip doesn't fit its timeline.
     */
    private static Instant readyAt(List<Leg> timeline, String home, Trip trip, Duration turnaround) {
        Leg first = trip.first();
        Leg last = trip.last();
        Leg prev = null;
        Leg next = null;
        for (Leg l : timeline) {
            if (!l.departure().isAfter(first.departure())) {
                prev = l;
            } else {
                next = l;
                break;
            }
        }

        Instant ready;
        if (prev == null) {
            if (!home.equals(first.origin())) {
                return null;
            }
            ready = Instant.MIN;
        } else {
            if (!prev.destination().equals(first.origin())) {
                return null;
            }
            ready = prev.arrival().plus(turnaround);
            if (ready.isAfter(first.departure())) {
                return null;
            }
        }

        if (next != null) {
            if (!next.origin().equals(last.destination())
                    || last.arrival().plus(turnaround).isAfter(next.departure())) {
                return null;
            }
        }
        return ready;
    }
}
