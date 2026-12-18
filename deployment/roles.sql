-- Run as the bootstrap administrator only, on the dedicated Core database.
\set ON_ERROR_STOP on
\getenv runtime_password CORE_APP_PASSWORD
\getenv migration_password CORE_MIGRATION_PASSWORD
begin;
select 'create role opsirra_app login' where not exists
    (select from pg_roles where rolname = 'opsirra_app') \gexec
select 'create role opsirra_migrate login' where not exists
    (select from pg_roles where rolname = 'opsirra_migrate') \gexec
alter role opsirra_app nosuperuser nocreatedb nocreaterole noreplication nobypassrls password :'runtime_password';
alter role opsirra_migrate nosuperuser nocreatedb nocreaterole noreplication nobypassrls password :'migration_password';
revoke create on schema public from public;
grant usage on schema public to opsirra_app;
grant usage, create on schema public to opsirra_migrate;
-- Transfer only existing Phase 01 objects when upgrading an initialized volume.
alter table if exists public.flyway_schema_history owner to opsirra_migrate;
alter table if exists public.data_source owner to opsirra_migrate;
alter table if exists public.monitored_service owner to opsirra_migrate;
do $$
begin
    if to_regclass('public.data_source') is not null then
        grant select, insert, update on public.data_source to opsirra_app;
    end if;
    if to_regclass('public.monitored_service') is not null then
        grant select, insert on public.monitored_service to opsirra_app;
    end if;
end $$;
commit;
