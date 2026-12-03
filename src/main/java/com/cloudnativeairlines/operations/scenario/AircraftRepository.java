package com.cloudnativeairlines.operations.scenario;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AircraftRepository extends JpaRepository<Aircraft, String> {

    /** Next value of the tail-number sequence, for naming a newly purchased aircraft. */
    @Query(value = "SELECT nextval('aircraft_tail_seq')", nativeQuery = true)
    long nextTailNumber();
}
