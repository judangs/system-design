CREATE TABLE booking_outbox (
    event_id uuid PRIMARY KEY,
    booking_id uuid NOT NULL UNIQUE REFERENCES bookings (id) ON DELETE CASCADE,
    performance_id text NOT NULL,
    user_id text NOT NULL,
    confirmed_at timestamptz NOT NULL,
    published_at timestamptz
);

CREATE INDEX booking_outbox_pending_idx ON booking_outbox (confirmed_at, event_id)
    WHERE published_at IS NULL;

CREATE TABLE notifications (
    event_id uuid PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    performance_id text NOT NULL,
    user_id text NOT NULL,
    confirmed_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX notifications_booking_idx ON notifications (booking_id);
