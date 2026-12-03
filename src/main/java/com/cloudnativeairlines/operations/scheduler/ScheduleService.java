package com.cloudnativeairlines.operations.scheduler;

import com.cloudnativeairlines.operations.api.ApiException;
import com.cloudnativeairlines.operations.scenario.Aircraft;
import com.cloudnativeairlines.operations.scenario.AircraftRepository;
import com.cloudnativeairlines.operations.scenario.AircraftType;
import com.cloudnativeairlines.operations.scenario.AircraftTypeRepository;
import com.cloudnativeairlines.operations.scenario.Airport;
import com.cloudnativeairlines.operations.scenario.AirportRepository;
import com.cloudnativeairlines.operations.scenario.Route;
import com.cloudnativeairlines.operations.scenario.RouteRepository;
import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Leg;
import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Plane;
import com.cloudnativeairlines.operations.scheduler.AircraftAssigner.Trip;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds, summarizes, and resets a run's materialized schedule. A run's flights
 * come from the demand-driven daily timetable ({@link TimetablePlanner}); each
 * rotation is then assigned an aircraft that is available at its origin, has the
 * range, and is the right size for the passengers (see {@link AircraftAssigner}).
 */
@Service
public class ScheduleService {

    private final RouteRepository routes;
    private final AirportRepository airports;
    private final AircraftRepository aircraft;
    private final AircraftTypeRepository aircraftTypes;
    private final RunRepository runs;
    private final FlightInstanceRepository flightInstances;
    private final OperationalEventRepository events;
    private final int defaultHorizonDays;
    private final ScheduleSettings settings;

    public ScheduleService(RouteRepository routes,
            AirportRepository airports, AircraftRepository aircraft,
            AircraftTypeRepository aircraftTypes, RunRepository runs,
            FlightInstanceRepository flightInstances, OperationalEventRepository events,
            ScheduleSettings settings,
            @Value("${operations.schedule.horizon-days:7}") int defaultHorizonDays) {
        this.routes = routes;
        this.airports = airports;
        this.aircraft = aircraft;
        this.aircraftTypes = aircraftTypes;
        this.runs = runs;
        this.flightInstances = flightInstances;
        this.events = events;
        this.defaultHorizonDays = defaultHorizonDays;
        this.settings = settings;
    }

    /** Summary of a run's schedule. */
    public record RunSummary(String runId, Instant start, int horizonDays, long flightCount,
            long unassignedCount) {
    }

    @Transactional
    public RunSummary buildRun(String runId, Instant start, Integer horizonDays) {
        if (runs.existsById(runId) || flightInstances.existsByRunId(runId)) {
            throw ApiException.conflict(
                    "Run " + runId + " is already initialized; DELETE it first to rebuild");
        }
        int horizon = horizonDays != null ? horizonDays : defaultHorizonDays;
        if (horizon <= 0) {
            throw ApiException.invalidRequest("horizon_days must be positive");
        }

        Map<String, Airport> airportsByCode = airports.findAll().stream()
                .collect(Collectors.toMap(Airport::getCode, Function.identity()));
        List<TimetablePlanner.RouteSpec> specs = new ArrayList<>();
        for (Route r : routes.findAll()) {
            if (r.getFlightNumberBase() == null) {
                continue; // not part of the timetable
            }
            if (!airportsByCode.containsKey(r.getOriginCode())
                    || !airportsByCode.containsKey(r.getDestinationCode())) {
                throw ApiException.invalidRequest("Route " + r.getId() + " references an unknown airport");
            }
            specs.add(new TimetablePlanner.RouteSpec(r.getId(), r.getOriginCode(),
                    r.getDestinationCode(), r.getBlockMinutes(), r.getDailyDemand(),
                    r.getFlightNumberBase(), r.getOffsetMinutes(), r.getReturnRouteId()));
        }
        if (specs.isEmpty()) {
            throw ApiException.invalidRequest("No routes are configured in the timetable");
        }
        List<TimetablePlanner.Rotation> rotations;
        try {
            rotations = TimetablePlanner.plan(specs,
                    code -> ZoneId.of(airportsByCode.get(code).getTimezone()),
                    start.atZone(java.time.ZoneOffset.UTC).toLocalDate(),
                    settings.planningPassengers(), settings.turnaround());
        } catch (IllegalArgumentException ex) {
            throw ApiException.invalidRequest(ex.getMessage());
        }

        lockAssignments();
        Instant horizonEnd = start.plus(Duration.ofDays(horizon));
        List<FlightInstance> instances = ScheduleGenerator.generate(
                runId, start, horizonEnd, rotations, settings.turnaround());

        runs.save(new Run(runId, start, horizon, Instant.now()));
        flightInstances.saveAll(instances);
        assign(instances, start);

        long unassigned = instances.stream().filter(i -> i.getAircraftId() == null).count();
        return new RunSummary(runId, start, horizon, instances.size(), unassigned);
    }

    /**
     * Try to give every still-unassigned flight departing at or after {@code now} an
     * aircraft, for example after the fleet has grown. Existing assignments are left
     * alone. Returns how many flights were newly assigned.
     */
    @Transactional
    public int assignOpenFlights(String runId, Instant now) {
        lockAssignments();
        List<FlightInstance> instances = flightInstances.findByRunIdOrderByScheduledDepartureAsc(runId);
        return assign(instances, now);
    }

    @Transactional(readOnly = true)
    public RunSummary getRun(String runId) {
        Run run = runs.findById(runId)
                .orElseThrow(() -> ApiException.notFound("No run with id " + runId));
        return new RunSummary(run.getRunId(), run.getStartAt(), run.getHorizonDays(),
                flightInstances.countByRunId(runId),
                flightInstances.countByRunIdAndStatus(runId, "unassigned"));
    }

    @Transactional
    public void resetRun(String runId) {
        events.deleteByRunId(runId);
        flightInstances.deleteByRunId(runId);
        runs.deleteByRunId(runId);
    }

    /** Serialize assignment changes so concurrent builds/purchases can't double-book an aircraft. */
    private void lockAssignments() {
        flightInstances.lockAssignments();
    }

    private int assign(List<FlightInstance> instances, Instant now) {
        Map<String, Airport> airportsByCode = airports.findAll().stream()
                .collect(Collectors.toMap(Airport::getCode, Function.identity()));
        Map<String, AircraftType> typesById = aircraftTypes.findAll().stream()
                .collect(Collectors.toMap(AircraftType::getId, Function.identity()));

        List<Plane> fleet = new ArrayList<>();
        Map<String, Integer> seatsByAircraft = new HashMap<>();
        for (Aircraft a : aircraft.findAll()) {
            AircraftType type = typesById.get(a.getType());
            if (type != null) {
                fleet.add(new Plane(a.getId(), type.getRangeNm(), type.getSeats(), a.getBaseAirportCode()));
                seatsByAircraft.put(a.getId(), type.getSeats());
            }
        }

        Map<String, FlightInstance> byId = new HashMap<>();
        Map<String, List<Leg>> assigned = new HashMap<>();
        Map<String, List<Leg>> openByRotation = new LinkedHashMap<>();
        for (FlightInstance i : instances) {
            byId.put(i.getId(), i);
            if (i.getAircraftId() != null) {
                assigned.computeIfAbsent(i.getAircraftId(), k -> new ArrayList<>())
                        .add(toLeg(i, airportsByCode));
            } else if (!i.getScheduledDeparture().isBefore(now)) {
                String rotation = i.getRotationId() != null ? i.getRotationId() : i.getId();
                openByRotation.computeIfAbsent(rotation, k -> new ArrayList<>())
                        .add(toLeg(i, airportsByCode));
            }
        }
        List<Trip> open = openByRotation.values().stream()
                .map(legs -> {
                    List<Leg> sorted = new ArrayList<>(legs);
                    sorted.sort(Comparator.comparing(Leg::departure));
                    return new Trip(sorted);
                })
                .toList();

        Map<String, String> result = AircraftAssigner.assign(open, fleet, assigned, settings.turnaround());
        List<FlightInstance> changed = new ArrayList<>();
        result.forEach((flightId, aircraftId) -> {
            FlightInstance instance = byId.get(flightId);
            instance.assign(aircraftId, seatsByAircraft.get(aircraftId));
            changed.add(instance);
        });
        flightInstances.saveAll(changed);
        return changed.size();
    }

    private Leg toLeg(FlightInstance i, Map<String, Airport> airportsByCode) {
        Airport origin = airportsByCode.get(i.getOriginCode());
        Airport destination = airportsByCode.get(i.getDestinationCode());
        if (origin == null || destination == null) {
            throw ApiException.invalidRequest("Flight " + i.getFlightNumber()
                    + " references an unknown airport");
        }
        double distanceNm = GreatCircle.distanceNm(origin.getLatitude(), origin.getLongitude(),
                destination.getLatitude(), destination.getLongitude());
        return new Leg(i.getId(), i.getOriginCode(), i.getDestinationCode(),
                i.getScheduledDeparture(), i.getScheduledArrival(), distanceNm,
                i.getDemandPassengers());
    }
}
