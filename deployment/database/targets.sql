-- Operator-only seed after V5. Never change an existing registration or service binding.
\set ON_ERROR_STOP on
begin;
insert into database_target(id,name,environment,provider,profile_ref) values
('1fea2067-e9b9-498b-b5cc-d63a6e49c883','probe-postgresql','lab','postgresql','probepg'),
('0d57f042-91a1-4588-8107-80f7e277cf9c','probe-mysql','lab','mysql','probemy');
update database_target set enabled=true, revision=revision+1, updated_at=now()
where id in ('1fea2067-e9b9-498b-b5cc-d63a6e49c883','0d57f042-91a1-4588-8107-80f7e277cf9c');
commit;
