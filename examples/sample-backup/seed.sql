-- Fictional sample database used to produce examples/sample-backup/sample.dump.
-- All names and data are generated; nothing here refers to real people.
CREATE TABLE patients (
    id         integer PRIMARY KEY,
    full_name  text NOT NULL,
    email      text NOT NULL UNIQUE,
    created_at timestamptz NOT NULL
);

CREATE TABLE visits (
    id         integer PRIMARY KEY,
    patient_id integer NOT NULL,
    visited_at timestamptz NOT NULL,
    note       text,
    CONSTRAINT visits_patient_id_fkey FOREIGN KEY (patient_id) REFERENCES patients (id)
);

CREATE INDEX idx_visits_patient ON visits (patient_id);

INSERT INTO patients (id, full_name, email, created_at)
SELECT g, 'Patient ' || g, 'patient' || g || '@example.com', now() - (g || ' hours')::interval
FROM generate_series(1, 1200) AS g;

-- Visits are spread over the last ~100 days before the dump was taken.
INSERT INTO visits (id, patient_id, visited_at, note)
SELECT g, 1 + (g % 1200), now() - ((g % 2400) || ' hours')::interval, 'Routine visit ' || g
FROM generate_series(1, 3000) AS g;
