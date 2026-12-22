-- One bounded, typed checkpoint per planning or reasoning call. V6 rows remain unchanged.
create table investigation_reasoning (
    investigation_id uuid not null references investigation,
    ordinal integer not null check (ordinal between 1 and 8),
    owner_id uuid not null,
    recorded_at timestamptz not null default clock_timestamp(),
    decision text not null check (octet_length(decision) between 2 and 8192
        and jsonb_typeof(decision::jsonb) = 'object'),
    primary key (investigation_id,ordinal)
);

create function guard_reasoning_append() returns trigger language plpgsql as $$
begin
    perform 1 from investigation where id=new.investigation_id and status='RUNNING'
        and owner_id=new.owner_id and lease_until>clock_timestamp() for update;
    if not found then raise exception 'Investigation closed or expired'; end if;
    if new.ordinal <> (select count(*)+1 from investigation_reasoning where investigation_id=new.investigation_id)
        then raise exception 'Invalid reasoning ordinal'; end if;
    return new;
end $$;
create trigger reasoning_append before insert on investigation_reasoning
    for each row execute function guard_reasoning_append();

do $$
begin
    if current_user = 'opsirra_migrate' then
        grant select, insert(investigation_id, ordinal, owner_id, decision)
            on investigation_reasoning to opsirra_app;
    end if;
end $$;
