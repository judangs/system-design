CREATE TABLE payment_attempts (
    id uuid PRIMARY KEY,
    performance_id text NOT NULL,
    seat_id text NOT NULL,
    hold_id uuid NOT NULL,
    user_id text NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING', 'CONFIRMED', 'FAILED', 'REFUND_REQUIRED')),
    confirmed_at timestamptz,
    CHECK ((status = 'CONFIRMED') = (confirmed_at IS NOT NULL)),
    FOREIGN KEY (performance_id, seat_id) REFERENCES seats (performance_id, id)
);

CREATE UNIQUE INDEX payment_attempts_one_pending_per_hold
    ON payment_attempts (hold_id) WHERE status = 'PENDING';

CREATE TABLE booking_idempotency_keys (
    user_id text NOT NULL,
    key_value varchar(128) NOT NULL,
    performance_id text NOT NULL,
    seat_id text NOT NULL,
    hold_id uuid NOT NULL,
    response_http_status integer,
    response_booking_id uuid,
    response_status text,
    response_confirmed_at timestamptz,
    PRIMARY KEY (user_id, key_value),
    -- The claim and its response become visible together at transaction commit.
    CHECK (
        (response_http_status IS NULL AND response_booking_id IS NULL
            AND response_status IS NULL AND response_confirmed_at IS NULL)
        OR (response_http_status IS NOT NULL AND response_booking_id IS NOT NULL AND response_status IS NOT NULL
            AND ((response_http_status = 202 AND response_status = 'PENDING' AND response_confirmed_at IS NULL)
              OR (response_http_status = 200 AND response_status = 'CONFIRMED' AND response_confirmed_at IS NOT NULL)))
    )
);
