package com.cloudnativeairlines.operations.scenario;

import com.cloudnativeairlines.operations.api.Pagination;
import com.cloudnativeairlines.operations.scenario.dto.RouteDto;
import com.cloudnativeairlines.operations.scheduler.GreatCircle;
import com.cloudnativeairlines.operations.scheduler.ScheduleSettings;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner;
import com.cloudnativeairlines.operations.scheduler.TimetablePlanner.RouteSpec;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/routes")
public class RouteController {

    private final RouteRepository routes;
    private final AirportRepository airports;
    private final ScheduleSettings settings;

    public RouteController(RouteRepository routes, AirportRepository airports,
            ScheduleSettings settings) {
        this.routes = routes;
        this.airports = airports;
        this.settings = settings;
    }

    public record RouteListResponse(List<RouteDto> routes, Pagination pagination) {
    }

    @GetMapping
    public RouteListResponse list() {
        Map<String, Airport> byCode = airports.findAll().stream()
                .collect(Collectors.toMap(Airport::getCode, Function.identity()));
        List<Route> all = routes.findAll(Sort.by("id"));
        Map<String, Integer> frequencies = TimetablePlanner.frequencies(
                all.stream().filter(r -> r.getFlightNumberBase() != null)
                        .map(r -> new RouteSpec(r.getId(), r.getOriginCode(), r.getDestinationCode(),
                                r.getBlockMinutes(), r.getDailyDemand(), r.getFlightNumberBase(),
                                r.getOffsetMinutes(), r.getReturnRouteId()))
                        .toList(),
                settings.planningPassengers());
        List<RouteDto> items = all.stream()
                .map(r -> RouteDto.from(r, distanceNm(r, byCode), frequencies.getOrDefault(r.getId(), 0)))
                .toList();
        return new RouteListResponse(items, Pagination.of(items.size()));
    }

    static int distanceNm(Route r, Map<String, Airport> byCode) {
        Airport o = byCode.get(r.getOriginCode());
        Airport d = byCode.get(r.getDestinationCode());
        return (int) Math.round(GreatCircle.distanceNm(
                o.getLatitude(), o.getLongitude(), d.getLatitude(), d.getLongitude()));
    }
}
