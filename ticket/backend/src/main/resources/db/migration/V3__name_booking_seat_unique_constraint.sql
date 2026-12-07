-- V1 already enforces one booking per seat. Keep its index and name the constraint explicitly.
ALTER TABLE bookings
    RENAME CONSTRAINT bookings_performance_id_seat_id_key TO uq_bookings_performance_seat;
