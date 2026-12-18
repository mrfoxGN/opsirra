\set ON_ERROR_STOP on
\getenv runtime_password LAB_APP_PASSWORD
begin;
select 'create role shop_app login' where not exists
    (select from pg_roles where rolname = 'shop_app') \gexec
alter role shop_app nosuperuser nocreatedb nocreaterole noreplication nobypassrls password :'runtime_password';
revoke create on schema public from public;
grant usage on schema public to shop_app;
create sequence if not exists public.receipt;
grant usage on sequence public.receipt to shop_app;
commit;
