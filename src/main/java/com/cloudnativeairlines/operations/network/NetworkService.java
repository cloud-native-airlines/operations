package com.cloudnativeairlines.operations.network;

import com.cloudnativeairlines.operations.api.ApiException;
import com.cloudnativeairlines.operations.scenario.AircraftType;
import com.cloudnativeairlines.operations.scenario.AircraftTypeRepository;
import com.cloudnativeairlines.operations.scenario.Airport;
import com.cloudnativeairlines.operations.scenario.AirportRepository;
import com.cloudnativeairlines.operations.scenario.Route;
import com.cloudnativeairlines.operations.scenario.RouteRepository;
import com.cloudnativeairlines.operations.scheduler.FlightInstance;
import com.cloudnativeairlines.operations.scheduler.FlightInstanceRepository;
import com.cloudnativeairlines.operations.scheduler.GreatCircle;
import com.cloudnativeairlines.operations.scheduler.ScheduleSettings;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.RouteSpec;
import com.cloudnativeairlines.operations.sim.SimClient;
import com.cloudnativeairlines.operations.sim.SimClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * How well the fleet is serving customer demand: for a window of the run's
 * schedule, each route's passengers wanting to fly, seats offered, passengers
 * booked and passengers left behind, plus where buying an aircraft would help.
 */
@Service
public class NetworkService {

    private final RouteRepository routes;
    private final AirportRepository airports;
    private final AircraftTypeRepository aircraftTypes;
    private final FlightInstanceRepository flightInstances;
    private final ScheduleSettings settings;
    private final SimClient sim;

    public NetworkService(RouteRepository routes, AirportRepository airports,
            AircraftTypeRepository aircraftTypes, FlightInstanceRepository flightInstances,
            ScheduleSettings settings, SimClient sim) {
        this.routes = routes;
        this.airports = airports;
        this.aircraftTypes = aircraftTypes;
        this.flightInstances = flightInstances;
        this.settings = settings;
        this.sim = sim;
    }

    /**
     * One route's load over the window. {@code needsAircraftAt}/{@code suggestedTypes} appear
     * when flights lack an aircraft: the airport such an aircraft must start at, and the
     * buyable types delivered there that can fly the route, best fit first (the smallest
     * that seats the busiest unflown flight, then the rest from large to small).
     */
    public record RouteLoad(
            String routeId,
            String originCode,
            String destinationCode,
            int distanceNm,
            int dailyDemand,
            int flightsPerDay,
            int flights,
            int assignedFlights,
            int seats,
            int demand,
            int booked,
            int unserved,
            Double loadFactor,
            String needsAircraftAt,
            List<String> suggestedTypes) {
    }

    public record Totals(int flights, int assignedFlights, int seats, int demand, int booked,
            int unserved, Double loadFactor) {
    }

    public record Network(String runId, Instant from, Instant to, List<RouteLoad> routes, Totals totals) {
    }

    /** Mutable accumulator for one route. */
    private static final class Acc {
        int flights;
        int assigned;
        int seats;
        int demand;
        int booked;
        int busiestUnflown; // most passengers wanting any one flight that has no aircraft
    }

    @Transactional(readOnly = true)
    public Network network(String runId, Instant at, Integer withinHours) {
        int hours = withinHours != null ? withinHours : 24;
        if (hours <= 0) {
            throw ApiException.invalidRequest("within must be a positive number of hours");
        }
        if (runId == null || at == null) {
            SimClock clock = sim.clock();
            runId = runId != null ? runId : clock.runId();
            at = at != null ? at : clock.simulatedAt();
        }
        Instant to = at.plus(Duration.ofHours(hours));

        Map<String, Airport> airportsByCode = airports.findAll().stream()
                .collect(Collectors.toMap(Airport::getCode, Function.identity()));
        List<Route> allRoutes = routes.findAll(Sort.by("id"));
        Map<String, Route> byEnds = new HashMap<>();
        Map<String, Route> byId = new HashMap<>();
        for (Route r : allRoutes) {
            byEnds.put(r.getOriginCode() + ">" + r.getDestinationCode(), r);
            byId.put(r.getId(), r);
        }
        Map<String, Integer> frequencies = TimetablePlanner.frequencies(
                allRoutes.stream().filter(r -> r.getFlightNumberBase() != null)
                        .map(r -> new RouteSpec(r.getId(), r.getOriginCode(), r.getDestinationCode(),
                                r.getBlockMinutes(), r.getDailyDemand(), r.getFlightNumberBase(),
                                r.getOffsetMinutes(), r.getReturnRouteId()))
                        .toList(),
                settings.planningPassengers());

        Map<String, Acc> accs = new HashMap<>();
        for (FlightInstance f : flightInstances.findByRunIdOrderByScheduledDepartureAsc(runId)) {
            if (f.getScheduledDeparture().isBefore(at) || !f.getScheduledDeparture().isBefore(to)) {
                continue;
            }
            Route route = byEnds.get(f.getOriginCode() + ">" + f.getDestinationCode());
            if (route == null) {
                continue;
            }
            Acc acc = accs.computeIfAbsent(route.getId(), k -> new Acc());
            acc.flights++;
            acc.demand += f.getDemandPassengers();
            if (f.getAircraftId() == null) {
                acc.busiestUnflown = Math.max(acc.busiestUnflown, f.getDemandPassengers());
            } else {
                acc.assigned++;
                acc.seats += f.getSeats() == null ? 0 : f.getSeats();
                acc.booked += f.getPassengers() == null ? 0 : f.getPassengers();
            }
        }

        List<AircraftType> types = aircraftTypes.findAll(Sort.by("seats"));
        List<RouteLoad> loads = allRoutes.stream()
                .filter(r -> r.getFlightNumberBase() != null)
                .map(r -> {
                    Acc acc = accs.getOrDefault(r.getId(), new Acc());
                    String partner = partnerId(r, allRoutes);
                    int partnerBusiest = partner == null ? 0 : accs.getOrDefault(partner, new Acc()).busiestUnflown;
                    // A rotation is flown out and back by one aircraft, so size it for the busier leg.
                    int seatsNeeded = Math.max(acc.busiestUnflown, partnerBusiest);
                    return load(r, acc, seatsNeeded, byId, airportsByCode, frequencies, types);
                })
                .toList();

        int flights = 0, assigned = 0, seats = 0, demand = 0, booked = 0;
        for (RouteLoad l : loads) {
            flights += l.flights();
            assigned += l.assignedFlights();
            seats += l.seats();
            demand += l.demand();
            booked += l.booked();
        }
        Totals totals = new Totals(flights, assigned, seats, demand, booked, demand - booked,
                seats > 0 ? (double) booked / seats : null);
        return new Network(runId, at, to, loads, totals);
    }

    private static String partnerId(Route r, List<Route> all) {
        if (r.getReturnRouteId() != null) {
            return r.getReturnRouteId();
        }
        return all.stream().filter(o -> r.getId().equals(o.getReturnRouteId()))
                .map(Route::getId).findFirst().orElse(null);
    }

    private RouteLoad load(Route r, Acc acc, int seatsNeeded, Map<String, Route> byId, Map<String, Airport> airports,
            Map<String, Integer> frequencies, List<AircraftType> types) {
        int distance = distanceNm(r, airports);
        String needsAt = null;
        List<String> suggested = null;
        if (acc.assigned < acc.flights) {
            // A rotation is flown by an aircraft that starts at its outbound route's origin.
            Route outbound = r.getReturnRouteId() != null ? r : byId.values().stream()
                    .filter(o -> r.getId().equals(o.getReturnRouteId()))
                    .findFirst().orElse(r);
            needsAt = outbound.getOriginCode();
            String airport = needsAt;
            Comparator<AircraftType> bestFirst = Comparator
                    .comparing((AircraftType t) -> t.getSeats() < seatsNeeded) // big enough first
                    .thenComparing(t -> t.getSeats() >= seatsNeeded ? t.getSeats() : -t.getSeats());
            suggested = types.stream()
                    .filter(t -> t.getDeliveryAirportCode().equals(airport) && t.getRangeNm() >= distance)
                    .sorted(bestFirst)
                    .map(AircraftType::getId)
                    .toList();
        }
        return new RouteLoad(r.getId(), r.getOriginCode(), r.getDestinationCode(), distance,
                r.getDailyDemand(), frequencies.getOrDefault(r.getId(), 0), acc.flights, acc.assigned,
                acc.seats, acc.demand, acc.booked, acc.demand - acc.booked,
                acc.seats > 0 ? (double) acc.booked / acc.seats : null, needsAt, suggested);
    }

    private static int distanceNm(Route r, Map<String, Airport> airports) {
        Airport o = airports.get(r.getOriginCode());
        Airport d = airports.get(r.getDestinationCode());
        return (int) Math.round(GreatCircle.distanceNm(
                o.getLatitude(), o.getLongitude(), d.getLatitude(), d.getLongitude()));
    }
}
