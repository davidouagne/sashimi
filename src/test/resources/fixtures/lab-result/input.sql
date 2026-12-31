CREATE TABLE lab.sample (
    id bigserial PRIMARY KEY
);

CREATE TABLE lab.result (
    id bigint NOT NULL,
    sample_id bigint NOT NULL,
    device_id bigint,
    sequence_number int8,
    attempts integer,
    CONSTRAINT result_pkey PRIMARY KEY (id),
    CONSTRAINT result_sample_fkey FOREIGN KEY (sample_id) REFERENCES lab.sample (id),
    CONSTRAINT result_device_fkey FOREIGN KEY (device_id) REFERENCES lab.device (id),
    CONSTRAINT result_sequence_check CHECK (sequence_number >= attempts)
);

COMMENT ON TABLE lab.result IS 'Laboratory result';
COMMENT ON COLUMN lab.result.sequence_number IS 'Rank of the result for its sample';
