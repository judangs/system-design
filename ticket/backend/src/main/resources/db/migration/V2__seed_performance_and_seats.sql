INSERT INTO performances (id, title, starts_at)
VALUES ('p1', '한여름 밤의 꿈', '2027-06-05T10:00:00Z');

INSERT INTO seats (performance_id, id, row_label, seat_number)
SELECT 'p1', chr(64 + row_number) || seat_number, chr(64 + row_number), seat_number
FROM generate_series(1, 10) AS seat_rows(row_number)
CROSS JOIN generate_series(1, 10) AS seat_numbers(seat_number);
