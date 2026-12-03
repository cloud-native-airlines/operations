-- Fleet in the database, a fixed daily timetable, and per-flight aircraft
-- assignment (replacing the single-aircraft "grand tour" template).

-- ---------------------------------------------------------------- airports
-- Seattle and New York are where newly purchased Boeing / Airbus aircraft are
-- delivered; Denver and St. Maarten are on the timetable.
INSERT INTO airport (code, name, latitude, longitude, timezone) VALUES
    ('SEA', 'Seattle-Tacoma International',          47.4502, -122.3088, 'America/Los_Angeles'),
    ('JFK', 'New York John F. Kennedy International', 40.6413,  -73.7781, 'America/New_York'),
    ('DEN', 'Denver International',                   39.8561, -104.6737, 'America/Denver'),
    ('SXM', 'Princess Juliana International',         18.0410,  -63.1089, 'America/Puerto_Rico')
ON CONFLICT (code) DO NOTHING;

-- ----------------------------------------------------------- aircraft types
-- The catalog of aircraft the airline can own. range_nm is the maximum leg
-- length (nautical miles) an aircraft of the type can be assigned; the values
-- are approximate published figures. delivery_airport_code is where a newly
-- purchased aircraft of the type appears.
CREATE TABLE aircraft_type (
    id                    TEXT PRIMARY KEY,
    manufacturer          TEXT NOT NULL,
    model                 TEXT NOT NULL,
    range_nm              INTEGER NOT NULL CHECK (range_nm > 0),
    seats                 INTEGER NOT NULL CHECK (seats > 0),
    delivery_airport_code TEXT NOT NULL REFERENCES airport (code)
);

INSERT INTO aircraft_type (id, manufacturer, model, range_nm, seats, delivery_airport_code) VALUES
    ('B717-200',  'Boeing', '717-200',      1430, 110, 'SEA'),
    ('B737-800',  'Boeing', '737-800',      2935, 162, 'SEA'),
    ('B737-MAX8', 'Boeing', '737 MAX 8',    3550, 172, 'SEA'),
    ('B787-9',    'Boeing', '787-9',        7635, 290, 'SEA'),
    ('A220-300',  'Airbus', 'A220-300',     3350, 141, 'JFK'),
    ('A320',      'Airbus', 'A320',         3300, 150, 'JFK'),
    ('A321neo',   'Airbus', 'A321neo',      4000, 196, 'JFK'),
    ('A330-900',  'Airbus', 'A330-900neo',  7200, 287, 'JFK');

ALTER TABLE aircraft
    ADD CONSTRAINT aircraft_type_fk FOREIGN KEY (type) REFERENCES aircraft_type (id);

-- --------------------------------------------------------------- seed fleet
-- N100CA already exists (V3). base_airport_code is where an aircraft starts each
-- run. Tail numbers for aircraft bought later continue from this sequence.
INSERT INTO aircraft (id, type, base_airport_code) VALUES
    ('N101CA', 'B717-200',  'RST'),
    ('N102CA', 'B737-800',  'MSP'),
    ('N103CA', 'A220-300',  'MSP'),
    ('N104CA', 'B717-200',  'DEN'),
    ('N105CA', 'B737-MAX8', 'DEN')
ON CONFLICT (id) DO NOTHING;

CREATE SEQUENCE aircraft_tail_seq START 106;

-- ------------------------------------------------------------------ routes
-- The old tour legs go away; RST-MSP stays.
DROP TABLE tour_leg;
DROP TABLE tour;
DELETE FROM route WHERE id IN ('MSP-SFO', 'SFO-ATL', 'ATL-RST');

INSERT INTO route (id, origin_code, destination_code, block_minutes) VALUES
    ('MSP-RST', 'MSP', 'RST',  40),
    ('MSP-SXM', 'MSP', 'SXM', 300),
    ('SXM-MSP', 'SXM', 'MSP', 300),
    ('RST-DEN', 'RST', 'DEN', 125),
    ('DEN-RST', 'DEN', 'RST', 125)
ON CONFLICT (id) DO NOTHING;

-- --------------------------------------------------------------- timetable
-- The hard-coded schedule: every flight runs daily at departure_utc. Which
-- aircraft flies each one is decided per run when the schedule is materialized.
CREATE TABLE schedule_flight (
    flight_number TEXT PRIMARY KEY,
    route_id      TEXT NOT NULL REFERENCES route (id),
    departure_utc TIME NOT NULL
);

INSERT INTO schedule_flight (flight_number, route_id, departure_utc) VALUES
    ('CNA100', 'RST-MSP', '15:00'),
    ('CNA101', 'MSP-RST', '17:00'),
    ('CNA102', 'RST-MSP', '19:00'),
    ('CNA103', 'MSP-RST', '21:00'),
    ('CNA200', 'MSP-SXM', '14:30'),
    ('CNA201', 'SXM-MSP', '21:00'),
    ('CNA300', 'RST-DEN', '15:00'),
    ('CNA301', 'DEN-RST', '18:30');

-- ------------------------------------------------------ flight assignments
-- A flight can exist without an aircraft when none is available / capable.
ALTER TABLE flight_instance ALTER COLUMN aircraft_id DROP NOT NULL;
ALTER TABLE flight_instance DROP CONSTRAINT flight_instance_status_check;
ALTER TABLE flight_instance ADD CONSTRAINT flight_instance_status_check
    CHECK (status IN ('unassigned', 'scheduled', 'departed', 'arrived'));
