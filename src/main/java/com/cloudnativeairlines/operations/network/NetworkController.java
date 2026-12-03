package com.cloudnativeairlines.operations.network;

import java.time.Instant;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Demand vs. capacity for the airline's routes over a window of the schedule. */
@RestController
@RequestMapping("/api/v1/network")
public class NetworkController {

    private final NetworkService network;

    public NetworkController(NetworkService network) {
        this.network = network;
    }

    @GetMapping
    public NetworkService.Network get(
            @RequestParam(name = "run_id", required = false) String runId,
            @RequestParam(name = "at", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at,
            @RequestParam(name = "within", required = false) Integer within) {
        return network.network(runId, at, within);
    }
}
