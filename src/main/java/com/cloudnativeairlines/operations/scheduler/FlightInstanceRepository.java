package com.cloudnativeairlines.operations.scheduler;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface FlightInstanceRepository extends JpaRepository<FlightInstance, String> {

    boolean existsByRunId(String runId);

    long countByRunId(String runId);

    long countByRunIdAndStatus(String runId, String status);

    /** Transaction-scoped advisory lock serializing aircraft assignment across requests. */
    @Query(value = "SELECT CAST(pg_advisory_xact_lock(7001) AS text)", nativeQuery = true)
    String lockAssignments();

    List<FlightInstance> findByRunIdOrderByScheduledDepartureAsc(String runId);

    List<FlightInstance> findByRunIdAndAircraftIdOrderByScheduledDepartureAsc(
            String runId, String aircraftId);

    @Transactional
    long deleteByRunId(String runId);
}
