CREATE TABLE local_demo_round (
    id integer PRIMARY KEY CHECK (id = 1),
    generation bigint NOT NULL CHECK (generation > 0)
);

INSERT INTO local_demo_round (id, generation) VALUES (1, 1);
