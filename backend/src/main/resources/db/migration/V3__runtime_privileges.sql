-- Non-Compose installations may provision different runtime roles externally.
do $$
begin
    if current_user = 'opsirra_migrate' then
        grant select, insert, update on public.data_source to opsirra_app;
        grant select, insert on public.monitored_service to opsirra_app;
    end if;
end $$;
