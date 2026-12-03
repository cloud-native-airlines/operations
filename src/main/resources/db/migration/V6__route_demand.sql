-- Demand-driven network: routes carry customer demand, the timetable is derived
-- from routes (see TimetablePlanner), and flights carry demand / seats / booked
-- passengers. Replaces the hand-written timetable from V5.

-- ------------------------------------------------------------------ routes
-- daily_demand        passengers per day wanting to fly this route (one direction)
-- flight_number_base  first flight number; a route's flights are base, base+2, ...
--                     (a route and its return share a hundred: even out, odd back)
-- offset_minutes      shifts a rotation's departures later in the day so routes
--                     out of one airport don't all leave at once
-- return_route_id     set on the "outbound" route of a pair; the pair is flown as
--                     rotations (out, turnaround, back) by one aircraft
ALTER TABLE route ADD COLUMN daily_demand       INTEGER NOT NULL DEFAULT 0 CHECK (daily_demand >= 0);
ALTER TABLE route ADD COLUMN flight_number_base INTEGER UNIQUE;
ALTER TABLE route ADD COLUMN offset_minutes     INTEGER NOT NULL DEFAULT 0 CHECK (offset_minutes BETWEEN 0 AND 180);
ALTER TABLE route ADD COLUMN return_route_id    TEXT REFERENCES route (id);

INSERT INTO route (id, origin_code, destination_code, block_minutes) VALUES
    ('SEA-MSP', 'SEA', 'MSP', 190),
    ('MSP-SEA', 'MSP', 'SEA', 190),
    ('MSP-JFK', 'MSP', 'JFK', 145),
    ('JFK-MSP', 'JFK', 'MSP', 145),
    ('JFK-SXM', 'JFK', 'SXM', 220),
    ('SXM-JFK', 'SXM', 'JFK', 220)
ON CONFLICT (id) DO NOTHING;

UPDATE route r SET daily_demand = v.demand, flight_number_base = v.base, offset_minutes = v.off
FROM (VALUES
    ('RST-MSP', 330, 100,  0), ('MSP-RST', 330, 101, 0),
    ('MSP-SXM', 150, 200, 20), ('SXM-MSP', 150, 201, 0),
    ('RST-DEN', 240, 300, 30), ('DEN-RST', 240, 301, 0),
    ('SEA-MSP', 360, 400,  0), ('MSP-SEA', 360, 401, 0),
    ('MSP-JFK', 480, 500, 50), ('JFK-MSP', 480, 501, 0),
    ('JFK-SXM', 240, 600,  0), ('SXM-JFK', 240, 601, 0)
) AS v (id, demand, base, off)
WHERE r.id = v.id;

UPDATE route SET return_route_id = 'MSP-RST' WHERE id = 'RST-MSP';
UPDATE route SET return_route_id = 'SXM-MSP' WHERE id = 'MSP-SXM';
UPDATE route SET return_route_id = 'DEN-RST' WHERE id = 'RST-DEN';
UPDATE route SET return_route_id = 'MSP-SEA' WHERE id = 'SEA-MSP';
UPDATE route SET return_route_id = 'JFK-MSP' WHERE id = 'MSP-JFK';
UPDATE route SET return_route_id = 'SXM-JFK' WHERE id = 'JFK-SXM';

-- The hand-written timetable is replaced by one derived from route demand.
DROP TABLE schedule_flight;

-- ----------------------------------------------------------------- flights
-- demand_passengers  this flight's share of the route's daily demand
-- seats              the assigned aircraft's seats (null while unassigned)
-- passengers         booked passengers: min(demand, seats) (null while unassigned)
-- rotation_id        flight_instance id of the rotation's outbound flight; an
--                    outbound and its return share it and are assigned together
ALTER TABLE flight_instance ADD COLUMN demand_passengers INTEGER NOT NULL DEFAULT 0;
ALTER TABLE flight_instance ADD COLUMN seats             INTEGER;
ALTER TABLE flight_instance ADD COLUMN passengers        INTEGER;
ALTER TABLE flight_instance ADD COLUMN rotation_id       TEXT;

-- ------------------------------------------------------------------- fleet
-- Rotations start and end at the aircraft's base, so seed bases follow the
-- network: two at RST, three at MSP, one at SEA, two at JFK (one of which, a
-- 717, is too short-ranged for JFK-SXM). SEA-MSP and JFK-SXM are left a
-- rotation short on purpose; buying aircraft closes the gap.
UPDATE aircraft SET base_airport_code = 'JFK' WHERE id = 'N104CA' AND base_airport_code = 'DEN';
UPDATE aircraft SET base_airport_code = 'MSP' WHERE id = 'N105CA' AND base_airport_code = 'DEN';

INSERT INTO aircraft (id, type, base_airport_code) VALUES
    ('N106CA', 'B737-800', 'SEA'),
    ('N107CA', 'A321neo', 'JFK')
ON CONFLICT (id) DO NOTHING;

-- Tail numbers for aircraft bought later continue after the highest one in use.
SELECT setval('aircraft_tail_seq', GREATEST(107, COALESCE(
    (SELECT max(CAST(regexp_replace(id, '[^0-9]', '', 'g') AS INTEGER))
       FROM aircraft WHERE id ~ '^N[0-9]+CA$'), 0)));
