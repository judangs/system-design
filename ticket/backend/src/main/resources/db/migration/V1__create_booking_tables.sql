CREATE TABLE performances (
    id text PRIMARY KEY,
    title text NOT NULL,
    starts_at timestamptz NOT NULL
);

CREATE TABLE seats (
    performance_id text NOT NULL REFERENCES performances (id),
    id text NOT NULL,
    row_label text NOT NULL,
    seat_number integer NOT NULL CHECK (seat_number > 0),
    status text NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE', 'HELD', 'SOLD')),
    hold_id uuid UNIQUE,
    held_by text,
    hold_expires_at timestamptz,
    PRIMARY KEY (performance_id, id),
    UNIQUE (performance_id, row_label, seat_number),
    CHECK (
        (status = 'HELD' AND hold_id IS NOT NULL AND held_by IS NOT NULL AND hold_expires_at IS NOT NULL)
        OR
        (status IN ('AVAILABLE', 'SOLD') AND hold_id IS NULL AND held_by IS NULL AND hold_expires_at IS NULL)
    )
);

CREATE TABLE bookings (
    id uuid PRIMARY KEY,
    performance_id text NOT NULL,
    seat_id text NOT NULL,
    hold_id uuid NOT NULL UNIQUE,
    user_id text NOT NULL,
    confirmed_at timestamptz NOT NULL,
    UNIQUE (performance_id, seat_id),
    FOREIGN KEY (performance_id, seat_id) REFERENCES seats (performance_id, id)
);
