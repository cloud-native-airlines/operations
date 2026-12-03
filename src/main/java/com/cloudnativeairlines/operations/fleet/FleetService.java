package com.cloudnativeairlines.operations.fleet;

import com.cloudnativeairlines.operations.api.ApiException;
import com.cloudnativeairlines.operations.scenario.Aircraft;
import com.cloudnativeairlines.operations.scenario.AircraftRepository;
import com.cloudnativeairlines.operations.scenario.AircraftType;
import com.cloudnativeairlines.operations.scenario.AircraftTypeRepository;
import com.cloudnativeairlines.operations.scheduler.FlightInstance;
import com.cloudnativeairlines.operations.scheduler.FlightInstanceRepository;
import com.cloudnativeairlines.operations.scheduler.ScheduleService;
import com.cloudnativeairlines.operations.sim.SimClient;
import com.cloudnativeairlines.operations.sim.SimClock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Fleet roster with current-location derivation, and buying new aircraft. */
@Service
public class FleetService {

    private static final Logger log = LoggerFactory.getLogger(FleetService.class);

    private final AircraftRepository aircraft;
    private final AircraftTypeRepository aircraftTypes;
    private final FlightInstanceRepository flightInstances;
    private final ScheduleService schedule;
    private final SimClient sim;

    public FleetService(AircraftRepository aircraft, AircraftTypeRepository aircraftTypes,
            FlightInstanceRepository flightInstances, ScheduleService schedule, SimClient sim) {
        this.aircraft = aircraft;
        this.aircraftTypes = aircraftTypes;
        this.flightInstances = flightInstances;
        this.schedule = schedule;
        this.sim = sim;
    }

    /** The run and simulated time a request resolves against. */
    public record Context(String runId, Instant now) {
    }

    /**
     * Resolve the run and "now": explicit {@code runId}/{@code at} override the
     * Simulator clock, which supplies whichever is missing.
     */
    public Context resolveContext(String runId, Instant at) {
        if (runId != null && at != null) {
            return new Context(runId, at);
        }
        SimClock clock = sim.clock();
        return new Context(
                runId != null ? runId : clock.runId(),
                at != null ? at : clock.simulatedAt());
    }

    @Transactional(readOnly = true)
    public List<FleetAircraftDto> list(String runId, Instant at) {
        Context ctx = resolveContext(runId, at);
        Map<String, AircraftType> types = typesById();
        return aircraft.findAll(Sort.by("id")).stream()
                .map(a -> FleetAircraftDto.of(a, types.get(a.getType()), locationFor(a, ctx)))
                .toList();
    }

    @Transactional(readOnly = true)
    public FleetAircraftDto get(String id, String runId, Instant at) {
        Aircraft a = aircraft.findById(id)
                .orElseThrow(() -> ApiException.notFound("No aircraft with id " + id));
        Context ctx = resolveContext(runId, at);
        return FleetAircraftDto.of(a, typesById().get(a.getType()), locationFor(a, ctx));
    }

    @Transactional(readOnly = true)
    public List<AircraftTypeDto> types() {
        return aircraftTypes.findAll(Sort.by("manufacturer", "model")).stream()
                .map(AircraftTypeDto::from)
                .toList();
    }

    /**
     * Buy one aircraft of {@code typeId}. It joins the fleet parked at the type's
     * delivery airport, then the current run's unassigned flights are offered to the
     * enlarged fleet. If the Simulator can't be reached the purchase still succeeds;
     * the new aircraft is picked up when the next run's schedule is built.
     */
    @Transactional
    public FleetAircraftDto buy(String typeId) {
        AircraftType type = aircraftTypes.findById(typeId)
                .orElseThrow(() -> ApiException.invalidRequest("Unknown aircraft type " + typeId));

        Aircraft bought = aircraft.save(new Aircraft(
                "N" + aircraft.nextTailNumber() + "CA", type.getId(), type.getDeliveryAirportCode()));

        try {
            SimClock clock = sim.clock();
            int assigned = schedule.assignOpenFlights(clock.runId(), clock.simulatedAt());
            log.info("bought {} ({}); assigned {} open flights in run {}",
                    bought.getId(), type.getId(), assigned, clock.runId());
        } catch (ApiException ex) {
            log.warn("bought {} but could not offer it to the current run: {}",
                    bought.getId(), ex.getMessage());
        }

        return FleetAircraftDto.of(bought, type,
                AircraftLocation.atAirport(bought.getBaseAirportCode(), "base"));
    }

    private Map<String, AircraftType> typesById() {
        return aircraftTypes.findAll().stream()
                .collect(Collectors.toMap(AircraftType::getId, Function.identity()));
    }

    private AircraftLocation locationFor(Aircraft a, Context ctx) {
        List<FlightInstance> instances = flightInstances
                .findByRunIdAndAircraftIdOrderByScheduledDepartureAsc(ctx.runId(), a.getId());
        return LocationResolver.resolve(a.getBaseAirportCode(), instances, ctx.now());
    }
}
