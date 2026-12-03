package com.cloudnativeairlines.operations.scheduler;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Tunables shared by everything that plans or reasons about the timetable. */
@Component
public class ScheduleSettings {

    private final int planningPassengers;
    private final Duration turnaround;

    public ScheduleSettings(
            @Value("${operations.schedule.planning-passengers-per-flight:120}") int planningPassengers,
            @Value("${operations.schedule.turnaround-minutes:60}") int turnaroundMinutes) {
        this.planningPassengers = planningPassengers;
        this.turnaround = Duration.ofMinutes(turnaroundMinutes);
    }

    /** How many passengers a flight is planned to carry; sets a route's daily frequency. */
    public int planningPassengers() {
        return planningPassengers;
    }

    /** Minimum time an aircraft spends on the ground between two flights. */
    public Duration turnaround() {
        return turnaround;
    }
}
