package com.cloudnativeairlines.operations.scheduler;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Derives the daily timetable from the routes' passenger demand.
 *
 * <p>A route and its return form a pair that is flown as <b>rotations</b>: an
 * aircraft flies out, turns around, and flies back, so it ends the day where it
 * started. A pair gets as many rotations a day as its busier direction needs
 * (demand divided by the planning load), with outbound departures spread evenly
 * across the day in the origin's local time. Each return leaves one turnaround
 * after its outbound lands. A flight's demand is its route's daily demand split
 * across the day, weighted toward the morning and evening peaks. Pure and
 * DB-free so it can be unit-tested.
 */
public final class TimetablePlanner {

    /** Outbound departures are spread over [06:00, 21:00) local time. */
    static final int WINDOW_START_MINUTE = 6 * 60;
    static final int WINDOW_END_MINUTE = 21 * 60;

    private TimetablePlanner() {
    }

    /** A route as the planner sees it. */
    public record RouteSpec(String id, String originCode, String destinationCode, int blockMinutes,
            int dailyDemand, int flightNumberBase, int offsetMinutes, String returnRouteId) {
    }

    /** One flight of a rotation. */
    public record FlightTemplate(String flightNumber, String routeId, String originCode,
            String destinationCode, int blockMinutes, int demand) {
    }

    /**
     * One daily rotation: the outbound leaves at {@code departureLocal} in
     * {@code zone} (the origin's), and the inbound, if any, follows one turnaround
     * after the outbound lands.
     */
    public record Rotation(FlightTemplate outbound, FlightTemplate inbound, LocalTime departureLocal,
            ZoneId zone) {
    }

    /**
     * Plan every rotation of the day.
     *
     * @param zoneOf       airport code to its timezone
     * @param referenceDay a day used only to place return flights in local time when
     *                     weighting their demand
     */
    public static List<Rotation> plan(List<RouteSpec> routes, Function<String, ZoneId> zoneOf,
            LocalDate referenceDay, int planningPassengers, Duration turnaround) {
        Map<String, RouteSpec> byId = new HashMap<>();
        routes.forEach(r -> byId.put(r.id(), r));
        Set<String> returns = new HashSet<>();
        for (RouteSpec r : routes) {
            if (r.returnRouteId() != null) {
                if (!byId.containsKey(r.returnRouteId())) {
                    throw new IllegalArgumentException("Route " + r.id()
                            + " returns on unknown route " + r.returnRouteId());
                }
                returns.add(r.returnRouteId());
            }
        }

        List<Rotation> rotations = new ArrayList<>();
        List<RouteSpec> ordered = new ArrayList<>(routes);
        ordered.sort(Comparator.comparingInt(RouteSpec::flightNumberBase));
        for (RouteSpec out : ordered) {
            if (returns.contains(out.id())) {
                continue; // planned together with its outbound route
            }
            RouteSpec back = out.returnRouteId() == null ? null : byId.get(out.returnRouteId());
            rotations.addAll(planPair(out, back, zoneOf, referenceDay, planningPassengers, turnaround));
        }
        return rotations;
    }

    /** Flights per day on each route, both directions of a pair included. */
    public static Map<String, Integer> frequencies(List<RouteSpec> routes, int planningPassengers) {
        Map<String, RouteSpec> byId = new HashMap<>();
        routes.forEach(r -> byId.put(r.id(), r));
        Map<String, Integer> result = new HashMap<>();
        for (RouteSpec r : routes) {
            if (r.returnRouteId() == null || !byId.containsKey(r.returnRouteId())) {
                continue;
            }
            int n = frequency(r, byId.get(r.returnRouteId()), planningPassengers);
            result.put(r.id(), n);
            result.put(r.returnRouteId(), n);
        }
        for (RouteSpec r : routes) {
            result.computeIfAbsent(r.id(), id -> frequency(r, null, planningPassengers));
        }
        return result;
    }

    static int frequency(RouteSpec out, RouteSpec back, int planningPassengers) {
        int peak = Math.max(out.dailyDemand(), back == null ? 0 : back.dailyDemand());
        return Math.max(1, (int) Math.round((double) peak / planningPassengers));
    }

    private static List<Rotation> planPair(RouteSpec out, RouteSpec back, Function<String, ZoneId> zoneOf,
            LocalDate referenceDay, int planningPassengers, Duration turnaround) {
        int n = frequency(out, back, planningPassengers);
        ZoneId originZone = zoneOf.apply(out.originCode());
        int span = WINDOW_END_MINUTE - WINDOW_START_MINUTE;

        int[] minutes = new int[n];
        for (int i = 0; i < n; i++) {
            double m = WINDOW_START_MINUTE + (i + 0.5) * span / n + out.offsetMinutes();
            minutes[i] = (int) (Math.round(m / 5.0) * 5);
        }

        double[] outWeights = new double[n];
        double[] backWeights = new double[n];
        for (int i = 0; i < n; i++) {
            outWeights[i] = peakWeight(minutes[i] / 60);
            if (back != null) {
                LocalTime local = LocalTime.of(minutes[i] / 60, minutes[i] % 60);
                int hourAtDestination = referenceDay.atTime(local).atZone(originZone).toInstant()
                        .plus(Duration.ofMinutes(out.blockMinutes())).plus(turnaround)
                        .atZone(zoneOf.apply(back.originCode())).getHour();
                backWeights[i] = peakWeight(hourAtDestination);
            }
        }

        List<Rotation> rotations = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            FlightTemplate outbound = template(out, i, share(out.dailyDemand(), outWeights, i));
            FlightTemplate inbound = back == null ? null
                    : template(back, i, share(back.dailyDemand(), backWeights, i));
            rotations.add(new Rotation(outbound, inbound,
                    LocalTime.of(minutes[i] / 60, minutes[i] % 60), originZone));
        }
        return rotations;
    }

    private static FlightTemplate template(RouteSpec route, int index, int demand) {
        return new FlightTemplate("CNA" + (route.flightNumberBase() + 2 * index), route.id(),
                route.originCode(), route.destinationCode(), route.blockMinutes(), demand);
    }

    private static int share(int dailyDemand, double[] weights, int index) {
        double total = 0;
        for (double w : weights) {
            total += w;
        }
        return (int) Math.round(dailyDemand * weights[index] / total);
    }

    /** Morning and evening banks carry more passengers than the middle of the day. */
    static double peakWeight(int localHour) {
        if (localHour >= 6 && localHour < 9) {
            return 1.3;
        }
        if (localHour >= 16 && localHour < 19) {
            return 1.2;
        }
        return 1.0;
    }
}
