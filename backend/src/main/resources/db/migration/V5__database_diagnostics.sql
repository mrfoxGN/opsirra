-- Only logical references live in Core. Credentials and network settings are operator-owned.
create table database_target (
    id uuid primary key,
    name varchar(80) not null,
    environment varchar(80) not null,
    provider varchar(40) not null check (provider ~ '^[a-z][a-z0-9-]{1,39}$'),
    profile_ref varchar(64) not null check (profile_ref ~ '^[a-z][a-z0-9-]{0,63}$'),
    enabled boolean not null default false,
    revision bigint not null default 1 check (revision > 0),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (name, environment),
    unique (provider, profile_ref),
    unique (id, environment)
);

-- Both foreign keys must match the same immutable environment.
alter table monitored_service add constraint service_environment_key unique (id, environment);
create table service_database_binding (
    service_id uuid not null,
    database_target_id uuid not null,
    environment varchar(80) not null,
    relationship varchar(24) not null check (relationship in
        ('PRIMARY_STORE','READ_REPLICA','CACHE','SEARCH','ANALYTICS','OTHER')),
    enabled boolean not null,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    primary key (service_id, database_target_id),
    foreign key (service_id, environment) references monitored_service(id, environment),
    foreign key (database_target_id, environment) references database_target(id, environment)
);
create index binding_target on service_database_binding(database_target_id);

do $$
begin
    if current_user = 'opsirra_migrate' then
        grant select, insert(id, name, environment, provider, profile_ref), update(enabled, revision, updated_at) on database_target to opsirra_app;
        grant select, insert, update(enabled, relationship, updated_at) on service_database_binding to opsirra_app;
    end if;
end $$;
