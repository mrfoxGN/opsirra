alter table incident add constraint incident_service_key unique (id, service_id);

create table investigation (
    id uuid primary key,
    request_id uuid not null unique,
    correlation_id uuid not null,
    incident_id uuid not null,
    service_id uuid not null,
    environment varchar(80) not null,
    window_start timestamptz not null,
    window_end timestamptz not null,
    deadline timestamptz not null,
    created_at timestamptz not null default clock_timestamp(),
    started_at timestamptz,
    completed_at timestamptz,
    owner_id uuid,
    lease_until timestamptz,
    status text not null default 'PENDING',
    failure text not null default 'NONE',
    foreign key (incident_id, service_id) references incident(id, service_id),
    foreign key (service_id, environment) references monitored_service(id, environment),
    check (window_start < window_end and window_end <= deadline),
    check (started_at >= created_at and completed_at >= coalesce(started_at, created_at)),
    check ((status='RUNNING') = (owner_id is not null)
       and (status='RUNNING') = (lease_until is not null)),
    check ((status in ('PENDING','RUNNING')) = (completed_at is null)),
    check ((status='PENDING' and started_at is null)
        or status in ('CANCELLED','TIMED_OUT')
        or (status in ('RUNNING','COMPLETED','PARTIAL','FAILED','INTERRUPTED') and started_at is not null)),
    check (case status
        when 'CANCELLED' then failure='CANCELLED'
        when 'TIMED_OUT' then failure='DEADLINE'
        when 'INTERRUPTED' then failure='OWNER_LOST'
        when 'FAILED' then failure in ('UNAVAILABLE','PERMISSION_DENIED','UNSUPPORTED','INVALID_INPUT',
            'INVALID_OUTPUT','BUSY','LIMIT','INTERNAL_ERROR')
        when 'PARTIAL' then failure in ('UNAVAILABLE','PERMISSION_DENIED','UNSUPPORTED','INVALID_INPUT',
            'INVALID_OUTPUT','BUSY','LIMIT','INTERNAL_ERROR','DEADLINE','CANCELLED')
        else failure='NONE' end)
);
create index investigation_incident on investigation(incident_id, created_at desc);
create index investigation_service on investigation(service_id, created_at desc);
create index investigation_leases on investigation(lease_until) where status='RUNNING';

create table investigation_execution (
    id uuid primary key,
    investigation_id uuid not null references investigation,
    attempt text not null check (octet_length(attempt) between 1 and 4096),
    check ((attempt::jsonb->>'id')::uuid is not distinct from id
        and (attempt::jsonb#>>'{investigationId,value}')::uuid is not distinct from investigation_id),
    status text not null check (status in ('SUCCESS','PARTIAL','FAILED','CANCELLED','TIMEOUT')),
    failure text not null check (failure in ('NONE','UNAVAILABLE','PERMISSION_DENIED','UNSUPPORTED',
        'INVALID_INPUT','INVALID_OUTPUT','BUSY','LIMIT','DEADLINE','CANCELLED','INTERNAL_ERROR')),
    elapsed_nanos bigint not null check (elapsed_nanos >= 0),
    recorded_at timestamptz not null default clock_timestamp(),
    check ((status='SUCCESS') = (failure='NONE')),
    check (status='PARTIAL' or ((status='CANCELLED') = (failure='CANCELLED')
        and (status='TIMEOUT') = (failure='DEADLINE')))
);
create index investigation_attempts on investigation_execution(investigation_id, recorded_at, id);

create table investigation_evidence (
    id uuid primary key,
    execution_id uuid not null references investigation_execution,
    ordinal smallint not null check (ordinal between 0 and 99),
    source_id uuid not null,
    operation varchar(80) not null,
    observed_at timestamptz not null,
    collected_at timestamptz not null check (collected_at >= observed_at),
    metric varchar(80) not null,
    amount numeric,
    unit varchar(80),
    state varchar(80),
    unique(execution_id, ordinal),
    check ((state is null and amount is not null and unit is not null)
        or (state is not null and amount is null and unit is null)),
    check (abs(amount) < 1e38 and scale(amount) <= 12)
);

create function guard_investigation_transition() returns trigger language plpgsql as $$
begin
    if old.status = 'PENDING' and new.status in ('RUNNING','CANCELLED','TIMED_OUT') then
        return new;
    end if;
    if old.status = 'RUNNING' and new.started_at = old.started_at then
        if new.status = 'INTERRUPTED' and old.lease_until <= clock_timestamp() then return new; end if;
        if old.lease_until > clock_timestamp() and
           (new.status in ('COMPLETED','FAILED','PARTIAL','TIMED_OUT','CANCELLED')
            or (new.status='RUNNING' and new.owner_id=old.owner_id and new.lease_until >= old.lease_until))
            then return new;
        end if;
    end if;
    raise exception 'Invalid investigation transition';
end $$;
create trigger investigation_transition before update on investigation
    for each row execute function guard_investigation_transition();

-- Serialize appends with terminal transitions, even for direct runtime inserts.
create function guard_investigation_append() returns trigger language plpgsql as $$
declare
    run_id uuid;
begin
    if tg_table_name = 'investigation_execution' then
        run_id := new.investigation_id;
    else
        select investigation_id into run_id from investigation_execution where id=new.execution_id;
    end if;
    perform 1 from investigation where id=run_id and status='RUNNING'
        and lease_until>clock_timestamp() for update;
    if not found then raise exception 'Investigation closed or expired'; end if;
    if tg_table_name = 'investigation_execution' then
        if (select count(*) from investigation_execution where investigation_id=run_id) >= 64 then
            raise exception 'Attempt limit';
        end if;
    else
        if (select count(*) from investigation_execution x join investigation_evidence e on e.execution_id=x.id
            where x.investigation_id=run_id) >= 100 then raise exception 'Evidence limit'; end if;
    end if;
    return new;
end $$;
create trigger investigation_execution_append before insert on investigation_execution
    for each row execute function guard_investigation_append();
create trigger investigation_evidence_append before insert on investigation_evidence
    for each row execute function guard_investigation_append();

do $$
begin
    if current_user = 'opsirra_migrate' then
        grant select, insert(id, request_id, correlation_id, incident_id, service_id, environment,
            window_start, window_end, deadline), update(status, failure, started_at, completed_at,
            owner_id, lease_until) on investigation to opsirra_app;
        grant select, insert on investigation_execution, investigation_evidence to opsirra_app;
    end if;
end $$;
