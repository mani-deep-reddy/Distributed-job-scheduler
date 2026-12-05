CREATE TABLE scheduler_leader_lease (
    lease_name VARCHAR(64) PRIMARY KEY,
    leader_instance_id VARCHAR(128) NOT NULL,
    lease_expires_at TIMESTAMPTZ NOT NULL,
    fencing_token BIGINT NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Single coordinator lease row, immediately available for acquisition.
INSERT INTO scheduler_leader_lease (
    lease_name,
    leader_instance_id,
    lease_expires_at,
    fencing_token,
    updated_at
) VALUES (
    'primary-scheduler',
    '__unclaimed__',
    NOW(),
    1,
    NOW()
);
