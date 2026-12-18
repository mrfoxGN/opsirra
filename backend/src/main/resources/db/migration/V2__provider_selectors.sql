alter table monitored_service
    add column metrics_service varchar(80),
    add column metrics_environment varchar(80),
    add column metrics_service_label varchar(64) not null default 'service',
    add column metrics_environment_label varchar(64) not null default 'environment',
    add column logs_service varchar(80),
    add column logs_environment varchar(80),
    add column logs_service_label varchar(64) not null default 'service',
    add column logs_environment_label varchar(64) not null default 'environment',
    add column verification varchar(16) not null default 'UNVERIFIED'
        check (verification in ('VERIFIED', 'UNVERIFIED')),
    add constraint different_sources check (metrics_id <> logs_id);

update monitored_service
set metrics_service = name, metrics_environment = environment,
    logs_service = name, logs_environment = environment;

alter table monitored_service
    alter column metrics_service set not null,
    alter column metrics_environment set not null,
    alter column logs_service set not null,
    alter column logs_environment set not null,
    add constraint distinct_metric_labels check (metrics_service_label <> metrics_environment_label),
    add constraint distinct_log_labels check (logs_service_label <> logs_environment_label);

-- A single provider selector cannot represent two independent logical services.
create unique index monitored_metrics_identity on monitored_service
    (metrics_id, metrics_service_label, metrics_service, metrics_environment_label, metrics_environment);
create unique index monitored_logs_identity on monitored_service
    (logs_id, logs_service_label, logs_service, logs_environment_label, logs_environment);
