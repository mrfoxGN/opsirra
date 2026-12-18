create table data_source (
    id uuid primary key,
    name varchar(80) unique not null,
    integration_type varchar(20) not null check (integration_type in ('PROMETHEUS','LOKI')),
    endpoint varchar(512) not null,
    authentication_reference varchar(64),
    connection_status varchar(16) not null check (connection_status in ('UNKNOWN','CONNECTED','FAILED')),
    created_at timestamptz not null,
    updated_at timestamptz not null
);

create table monitored_service (
    id uuid primary key,
    name varchar(80) not null,
    environment varchar(80) not null,
    metrics_id uuid not null references data_source,
    logs_id uuid not null references data_source,
    unique (name, environment)
);
