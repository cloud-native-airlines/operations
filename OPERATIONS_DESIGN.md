# Cloud Native Airlines Operations — Design & Plan

Companion to [OPERATIONS_PROJECT_GOALS.md](OPERATIONS_PROJECT_GOALS.md). Records
the design decisions for the first version and the plan to build it.

## Decisions at a glance

| Topic | Decision | Rationale |
| --- | --- | --- |
| Stack | **Java 21 + Spring Boot + PostgreSQL + Flyway** | Per the goals; strong transactional/validation ergonomics for scheduling constraints; adds a JVM service to the polyglot demo. |
| Database | **Operations owns its own PostgreSQL** (separate from ADS-B) | Operations is the business source of truth; ADS-B owns only position reports. |
| Data split | **Scenario config vs. run state** | Reusable scenario (airports, aircraft types, the fleet, routes with their demand) persists; per-run flight instances/assignments/events reset per run. |
| Timetable | **Derived from route demand** | Routes are the fixed, pre-established network and carry customer demand; the daily timetable (frequency, times, flight numbers) follows from it, so adding or resizing a route changes the schedule. |
| Assignment | **Rotations to aircraft** | Each rotation (out, turnaround, back) is given an aircraft that will be at its origin by departure, has the range, and is the right size for the passengers. |
| Execution | **One flight pod per leg, started by a launcher** | Keeps the Flight = one leg + exit-on-landing design; the launcher starts each assigned leg at its departure, for every aircraft. |
| Telemetry | **None yet** | Consistent with the rest of the stack — a future auto-instrumentation target, not hand-wired now. |

## Demo intent: durable airline, ephemeral flights

A **Flight runtime is not the aircraft** — it represents a *flight in process* and
is deliberately **ephemeral**: it starts, flies one leg, and exits. The durable
things (the fleet, airports, routes, the schedule and what actually
happened) live here in **Operations**. Flight pods come and go against that
stable record.

That split is the point of the demo. The launcher producing a **pod per leg** —
pods starting, running, and stopping as the day progresses — models a system
driven by **lots of short-lived jobs** (think AI-training runs or bursty
workloads), which is a rich observability story: pod churn, scheduling, start/stop
latency, and failures against a durable control plane. Each aircraft flies its own
sequence of pods, and the fleet flying at once makes them concurrent.

## The MVP: a demand-driven network

### Routes and demand

Routes are pre-established (seeded) and each carries its **daily demand**:
passengers per day who want to fly it, one direction. A route and its return form
a pair flown as rotations.

| Route pair | Distance | Block | Demand (each way) | Flights/day |
| --- | --- | --- | --- | --- |
| RST ⇄ MSP | 66 nm | 0:40 | 330 | 3 |
| MSP ⇄ SXM | 2,206 nm | 5:00 | 150 | 1 |
| RST ⇄ DEN | 595 nm | 2:05 | 240 | 2 |
| SEA ⇄ MSP | 1,212 nm | 3:10 | 360 | 3 |
| MSP ⇄ JFK | 892 nm | 2:25 | 480 | 4 |
| JFK ⇄ SXM | 1,465 nm | 3:40 | 240 | 2 |

### Timetable (derived)

`TimetablePlanner` turns demand into the daily timetable:

- **Frequency** = demand ÷ the planning load (`operations.schedule.planning-passengers-per-flight`,
  120), rounded, at least 1; a pair uses its busier direction.
- **Times**: a pair's outbound departures are spread evenly across 06:00–21:00 in
  the *origin's local time* (airports carry timezones), nudged by the route's
  `offset_minutes` so routes out of one airport don't all leave at once. Each
  return leaves one turnaround after its outbound lands — the two form a
  **rotation** an aircraft flies out and back.
- **Flight numbers**: `CNA` + the route's base, +2 per daily frequency (outbound
  even, return odd — `CNA100`/`CNA101`, …).
- **Passengers per flight**: the route's daily demand split across its flights,
  weighted toward the morning (06–09) and evening (16–19) peaks.

### Fleet

The fleet lives in the database. A fresh database is seeded with eight aircraft,
each starting every run at its base. Because a rotation starts and ends at the
same airport, an aircraft's base is the airport it works from:

| Aircraft | Type | Base |
| --- | --- | --- |
| N100CA | Airbus A320 | RST |
| N101CA | Boeing 717-200 | RST |
| N102CA | Boeing 737-800 | MSP |
| N103CA | Airbus A220-300 | MSP |
| N105CA | Boeing 737 MAX 8 | MSP |
| N106CA | Boeing 737-800 | SEA |
| N107CA | Airbus A321neo | JFK |
| N104CA | Boeing 717-200 | JFK |

N104CA is a deliberate misfit: a 717's 1,430 nm range can't reach SXM (1,465 nm), so
it has no JFK rotation it can fly. The fleet is also a rotation short on SEA ⇄ MSP
and JFK ⇄ SXM, so those flights start unflown (and passengers left behind).

More aircraft are bought from the Operations UI (or `POST /api/v1/aircraft`). A
new aircraft is delivered to its type's **delivery airport**: Boeing to **SEA**,
Airbus to **JFK**. Each type has a **range** (nm) and **seats**; the catalog is
`GET /api/v1/aircraft-types`. There are no repositioning flights yet, so an
aircraft only flies rotations that start where it is. Buying a Boeing for SEA
(a 737-800 or larger) and an Airbus for JFK (A220-300 or larger) closes both gaps.

### Assigning aircraft

When a run is built, every rotation in the horizon becomes flight instances, and
each rotation is then given an aircraft (`AircraftAssigner`). Rotations are taken
in departure order; an aircraft can take a rotation when

1. its **range** covers the longest leg,
2. it will be at the **origin** by departure: its previous flight lands there and
   the turnaround (60 min) has elapsed, or it has no earlier flight and starts the
   run there, and
3. it stays connected to its **next** flight: that flight leaves from where the
   rotation ends, with enough turnaround.

Among the aircraft that fit, one whose **seats** cover the rotation's passengers on
both legs wins, the smallest such first (so big aircraft aren't spent on thin
routes). If none is big enough, the one that leaves the fewest passengers behind
wins. Ties go to whichever has been idle longest, then the lowest id. A rotation
nothing fits stays `unassigned` and is never flown. After an aircraft is bought,
the current run's unassigned rotations are offered to the enlarged fleet; existing
assignments are not changed.

Each flight records `demand`, the assigned `seats`, and booked `passengers`
(`min(demand, seats)`); the rest is `unserved_passengers`. `GET /api/v1/network`
rolls that up per route over a window — demand, seats, booked, load factor, and
for routes with unflown flights, which airport needs an aircraft and which
buyable types (best fit first) would fix it.

## Data storage

Operations' own PostgreSQL, with versioned Flyway migrations. Two tiers:

**Scenario config** — reusable, seeded by migration, not run-specific:

- `airport` — code (PK), name, latitude, longitude, timezone.
- `aircraft_type` — id (PK), manufacturer, model, range (nm), seats, delivery airport.
- `aircraft` — id/registration (PK), type, base airport (where it starts each
  run). Seeded with a handful; grows when aircraft are bought.
- `route` — origin + destination airport, and a scheduled **block minutes**
  (nominal flight time) used to compute arrival times.
- Routes also carry `daily_demand`, `flight_number_base`, `offset_minutes` and
  `return_route_id` (set on the outbound route of a pair); the timetable is
  derived from them rather than stored.

**Run state** — keyed by `run_id` (the Simulator's run), reset per run:

- `flight_instance` — run_id, flight number, route, scheduled_departure,
  scheduled_arrival, assigned aircraft (null when `unassigned`), status
  (`unassigned`/`scheduled`/`departed`/`arrived`), `demand_passengers`, `seats`,
  `passengers`, and `rotation_id` (the outbound flight's id, shared by a
  rotation's two legs).
- `operational_event` — run_id, event_id, flight_instance, aircraft, type
  (`departure`/`arrival`), `occurred_at` (simulated), `received_at` (real).
- Status is derived from accepted events plus explicit changes; **actual** times
  come from events' simulated `occurred_at`, never HTTP receipt time.

All times are UTC; airports keep timezone for FIDS local display. A reset deletes
a run's `flight_instance`/`operational_event` rows; scenario config is untouched.

### Run initialization

`POST /api/v1/runs/{runId}` with a run **start time** plans the timetable from the
routes' demand, expands it into `flight_instance` rows for every day from the
start until the horizon (rotations whose outbound leaves before the start are
skipped; a return may land just past the horizon), then assigns aircraft as
described above. The response reports how many flights were created and how many are
unassigned. Re-initializing an existing run is a `409` until it is `DELETE`d.

## API surface (Phase 1)

All run-specific reads/writes select a run explicitly.

| Method & path | Purpose |
| --- | --- |
| `GET /api/v1/airports` · `/airports/{code}` | Scenario airports |
| `GET /api/v1/aircraft` · `/aircraft/{id}` | Fleet, each with its type's range/seats and current location |
| `POST /api/v1/aircraft` | Buy an aircraft (`{"type": "B737-800"}`); it appears at its delivery airport and is offered the current run's unassigned flights |
| `GET /api/v1/aircraft-types` | The catalog of buyable types |
| `GET /api/v1/routes` | Routes with distance, daily demand and flights per day |
| `GET /api/v1/network?within=72` | Demand vs. capacity per route over a window: seats, booked, load factor, passengers left behind, and where buying an aircraft would help |
| `POST /api/v1/runs/{runId}` | Initialize a run from the scenario + start time |
| `GET /api/v1/runs/{runId}/flights` | The run's schedule (instances) |
| `GET /api/v1/runs/{runId}/aircraft/{id}/assignments` | **Assignment view** for an aircraft: ordered legs with airport coordinates, scheduled times, flight numbers, turnaround — everything needed to execute, no client-side joins |
| `POST /api/v1/runs/{runId}/events` | Record a departure/arrival event |
| `GET /api/v1/runs/{runId}/flights/{id}` | One instance: scheduled vs. actual + status |
| `GET /api/v1/runs/{runId}/airports/{code}/board` | FIDS: departures/arrivals for an airport + window |

### Validation (transactional)

- `scheduled_departure < scheduled_arrival`; referenced airports/aircraft/routes exist.
- An aircraft's assignments must not **overlap** in time.
- **Consecutive** legs must connect geographically (leg N+1 origin = leg N
  destination) and respect turnaround (`dep[N+1] ≥ arr[N] + turnaround`).
- Checks + writes in one transaction so concurrent changes can't create an
  incompatible assignment.

### Event lifecycle

`scheduled → departed → arrived`. Identical retries (same event_id + content) are
accepted without duplication; a reused event_id with different content is a
conflict (`409`). Out-of-order/late events preserve the record and must not move
an `arrived` flight back to `departed`. Events are validated against the
assignment (right aircraft/flight). Position reports are a **separate** stream —
Operations never infers departure/arrival from ADS-B.

## Executing the schedule: the launcher

Per the chosen model, each leg is flown by its **own Flight process that exits on
landing**, and a **launcher** (the Dispatcher) starts each assigned leg as
simulated time reaches its departure, for every aircraft:

```text
launcher (for run R):
  init run R in Operations (materialize schedule + assign aircraft)
  loop on simulated time, re-reading GET /flights?run_id=R periodically:
      for each assigned leg whose scheduled departure has passed
      (and that hasn't been launched):
          start a Flight for this leg with its plan (origin/dest coords,
            scheduled times, flight number, run_id, flight_instance_id,
            aircraft_id, Operations events URL)
      unassigned legs are skipped until an aircraft is assigned
```

- **Flight changes (Phase 2):** the Flight already flies a plan and reports
  positions to ADS-B. It additionally **reports departure/arrival events to
  Operations** (stable event_id = `{run}-{flightInstance}-{type}`, carrying the
  simulated occurrence time). It receives the leg's plan + Operations/event IDs
  from the launcher at start (extends the existing `FLIGHT_PLAN` config).
- **Compose realization:** the launcher runs Flight containers per leg via the
  host Docker (one container per leg, matching "pod per leg"). It tracks the
  simulated clock from the Simulator (NATS ticks or `GET /clock`) to time each
  leg's launch and the turnaround waits.
- **Kubernetes (later):** the launcher becomes a controller that creates a Job
  per leg; the main repo owns that packaging.

## Build plan

### Phase 1 — Operations backend (matches the goals' first milestone)

1. **Skeleton** — Spring Boot app, PostgreSQL, Flyway, config, `/actuator/health`,
   Dockerfile, build (Gradle), CI.
2. **Scenario schema + seed** — airports (RST/MSP/SFO/ATL), aircraft (N100CA),
   routes with block minutes, and the four-leg tour template.
3. **Run init + schedule** — `POST /runs/{runId}` materializes instances with the
   computed timeline + assignment; the assignment-view query.
4. **Assignment validation** — timing, existence, overlap, geographic continuity
   and turnaround, all transactional; tests incl. concurrent assignment attempts.
5. **Events + status** — `POST /runs/{runId}/events`; dedup/conflict/out-of-order
   with tested behavior; status derivation; actual vs scheduled.
6. **Queries** — flights, flight detail, FIDS airport board; run-scoped.
7. **Reset/run isolation** — per-run state deletion; reproducible init; tests.

**Phase 1 done when:** Operations runs locally with Postgres + migrations; a
sample run initializes the tour (4 instances, assigned, with turnaround); the
assignment query returns enough to fly each leg; invalid timing / overlaps /
geographically incompatible legs are rejected; events record simulated actual
times and advance status with documented duplicate/conflict/out-of-order
behavior; FIDS board queries return the needed fields; state is run-isolated;
and API examples demonstrate the flow with no other services running.

### Phase 2 — fly the tour (launcher + flight integration)

1. **Flight → Operations events** — the Flight posts departure/arrival events.
2. **Launcher** — sequences the legs (pod per leg), timing launches/turnarounds
   off simulated time; initializes the run in Operations.
3. **Compose** — add `operations` + its Postgres and the `launcher`; wire the
   end-to-end tour so pressing play flies RST→MSP→SFO→ATL→RST with 1-hour waits.

## Open items / boundary reconciliation

- **Airports now live in two places.** We seeded airports in ADS-B earlier
  (pragmatically, before Operations existed). Operations is the rightful owner
  (fleet/airports/routes). Decide whether to (a) make Operations authoritative and
  have the Flight Tracker fetch airports from Operations (ADS-B keeps none, or a
  position-only copy), or (b) leave ADS-B's copy for now and reconcile later. The
  MVP can seed both; long-term, Operations owns them.
- **Run start time** must align with the Simulator's run and scenario start so
  schedule times, positions, and events correlate. The launcher/demo tooling
  initializes the Operations run with the same `run_id` and start time.
- **Block minutes** per route are configured now; later they can derive from
  great-circle distance at a nominal cruise speed (consistent with the Flight
  model) or come from a real schedule.
- **Departure authorization** (Operations telling an aircraft it's cleared / not
  ready) is deferred; define that contract before aircraft behavior depends on
  actual availability.
