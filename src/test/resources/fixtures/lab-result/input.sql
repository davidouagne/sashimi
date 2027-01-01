CREATE TABLE lab.sample (
    id bigserial PRIMARY KEY
);

CREATE TABLE lab.result (
    id bigint NOT NULL,
    sample_id bigint NOT NULL,
    device_id bigint,
    sequence_number int8,
    attempts integer,
    measured_at timestamptz,
    validated_at timestamp(3) with time zone,
    daily_run time with time zone,
    CONSTRAINT result_pkey PRIMARY KEY (id),
    CONSTRAINT result_sample_fkey FOREIGN KEY (sample_id) REFERENCES lab.sample (id),
    CONSTRAINT result_device_fkey FOREIGN KEY (device_id) REFERENCES lab.device (id),
    CONSTRAINT result_sequence_check CHECK (sequence_number >= attempts),
    CONSTRAINT result_validation_check CHECK (validated_at >= measured_at)
);

COMMENT ON TABLE lab.result IS 'Laboratory result';
COMMENT ON COLUMN lab.result.sequence_number IS 'Rank of the result for its sample';
