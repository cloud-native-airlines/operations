package com.cloudnativeairlines.operations.scheduler;

import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.FlightTemplate;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.Rotation;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Expands the planned daily rotations into flight instances for a run: every
 * rotation whose outbound departs between the run's start and its horizon, with
 * the return following one turnaround after the outbound lands (a return may
 * therefore fall just past the horizon). Instances come back unassigned; aircraft
 * are chosen separately by {@link AircraftAssigner}. Pure and DB-free so it can be
 * unit-tested.
 */
public final class ScheduleGenerator {

    private ScheduleGenerator() {
    }

    private record Pending(Instant departure, FlightTemplate flight, int slot, boolean outbound) {
    }

    public static List<FlightInstance> generate(String runId, Instant start, Instant horizonEnd,
            List<Rotation> rotations, Duration turnaround) {
        List<Pending> pending = new ArrayList<>();
        int slot = 0;
        List<Rotation> byDeparture = new ArrayList<>();
        List<Instant> departures = new ArrayList<>();
        for (Rotation rotation : rotations) {
            LocalDate day = start.atZone(rotation.zone()).toLocalDate().minusDays(1);
            while (true) {
                Instant departure = day.atTime(rotation.departureLocal()).atZone(rotation.zone()).toInstant();
                if (!departure.isBefore(horizonEnd)) {
                    break;
                }
                if (!departure.isBefore(start)) {
                    byDeparture.add(rotation);
                    departures.add(departure);
                }
                day = day.plusDays(1);
            }
        }
        for (int i = 0; i < byDeparture.size(); i++) {
            Rotation rotation = byDeparture.get(i);
            Instant departure = departures.get(i);
            pending.add(new Pending(departure, rotation.outbound(), slot, true));
            if (rotation.inbound() != null) {
                Instant back = departure.plus(Duration.ofMinutes(rotation.outbound().blockMinutes()))
                        .plus(turnaround);
                pending.add(new Pending(back, rotation.inbound(), slot, false));
            }
            slot++;
        }
        pending.sort(Comparator.comparing(Pending::departure)
                .thenComparing(p -> p.flight().flightNumber()));

        Map<Integer, String> outboundIdBySlot = new HashMap<>();
        String[] ids = new String[pending.size()];
        for (int i = 0; i < pending.size(); i++) {
            ids[i] = runId + "-" + String.format("%04d", i);
            if (pending.get(i).outbound()) {
                outboundIdBySlot.put(pending.get(i).slot(), ids[i]);
            }
        }

        List<FlightInstance> instances = new ArrayList<>(pending.size());
        for (int i = 0; i < pending.size(); i++) {
            Pending p = pending.get(i);
            FlightTemplate f = p.flight();
            instances.add(new FlightInstance(ids[i], runId, f.flightNumber(), f.originCode(),
                    f.destinationCode(), null, p.departure(),
                    p.departure().plus(Duration.ofMinutes(f.blockMinutes())), f.demand(),
                    outboundIdBySlot.get(p.slot())));
        }
        return instances;
    }
}
