create table monitoring_rule (
    id uuid primary key,
    service_id uuid not null references monitored_service,
    kind text not null,
    enabled boolean not null,
    config text not null,
    revision bigint not null default 1,
    state text not null,
    evaluated_at timestamptz,
    unique(service_id,kind)
);
create index monitoring_due on monitoring_rule(evaluated_at nulls first,id) where enabled;

create table incident (
    id uuid primary key,
    rule_id uuid not null references monitoring_rule,
    service_id uuid not null references monitored_service,
    severity text not null,
    status text not null check(status in ('OPEN','RESOLVED')),
    opened_at timestamptz not null,
    snapshot text not null
);
create unique index one_open on incident(rule_id) where status='OPEN';
create index incident_listing on incident(opened_at desc,id);
create table incident_history (
    incident_id uuid not null references incident,
    status text not null,
    transition text not null,
    primary key(incident_id,status)
);
do $$
begin
    if current_user = 'opsirra_migrate' then
        grant select, insert, update on monitoring_rule, incident to opsirra_app;
        grant select, insert on incident_history to opsirra_app;
    end if;
end $$;
