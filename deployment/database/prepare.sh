#!/usr/bin/env bash
# Generate once. No existing secret directory or volume may be reused for a new fixture.
set -euo pipefail
umask 077
generate() {
    mkdir "$1"
    cd "$1"
    mkdir core pg my
    for item in core/PG_PASSWORD core/MY_PASSWORD core/MY_STORE_PASSWORD pg/admin my/admin; do
        openssl rand -hex 32 > "$item"
    done
    for engine in pg my; do
        ip=10.237.86.3
        if [[ $engine == my ]]; then ip=10.237.86.11; fi
        openssl req -x509 -nodes -newkey rsa:3072 -days 365 -subj "/CN=opsirra-$engine-ca" \
            -addext basicConstraints=critical,CA:TRUE -keyout "$engine-ca.key" -out "$engine/ca.crt"
        openssl req -new -nodes -newkey rsa:3072 -subj "/CN=$ip" \
            -keyout "$engine/server.key" -out "$engine.csr"
        printf 'subjectAltName=IP:%s\nextendedKeyUsage=serverAuth\nbasicConstraints=CA:FALSE\n' "$ip" > "$engine.ext"
        openssl x509 -req -in "$engine.csr" -CA "$engine/ca.crt" -CAkey "$engine-ca.key" \
            -set_serial 2 -days 90 -extfile "$engine.ext" -out "$engine/server.crt"
        openssl verify -purpose sslserver -verify_ip "$ip" -CAfile "$engine/ca.crt" "$engine/server.crt"
    done
    cp pg/ca.crt core/PG_CA
    keytool -importcert -noprompt -alias mysql -file my/ca.crt -keystore core/MY_STORE \
        -storetype PKCS12 -storepass:file core/MY_STORE_PASSWORD
    cat > pg/hba <<'HBA'
local all postgres peer
hostssl diagnostics opsirra_diag 10.237.86.2/32 scram-sha-256
HBA
    cat > pg/init.sql <<SQL
REVOKE ALL ON DATABASE diagnostics FROM PUBLIC;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
CREATE ROLE opsirra_diag LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '$(cat core/PG_PASSWORD)';
ALTER ROLE opsirra_diag SET default_transaction_read_only = on;
GRANT CONNECT ON DATABASE diagnostics TO opsirra_diag;
GRANT pg_read_all_stats TO opsirra_diag;
SQL
    cat > my/init.sql <<SQL
CREATE USER 'opsirra_diag'@'10.237.86.10' IDENTIFIED BY '$(cat core/MY_PASSWORD)' REQUIRE SSL;
GRANT SELECT ON performance_schema.global_status TO 'opsirra_diag'@'10.237.86.10';
GRANT SELECT ON performance_schema.events_errors_summary_global_by_error TO 'opsirra_diag'@'10.237.86.10';
SQL
    chmod 0440 core/* pg/* my/*
    chmod 0750 core pg my
}

if [[ ${1:-} == --test ]]; then
    generate "$2"
    exit
fi
[[ $EUID == 0 && $# == 2 && $1 =~ ^[0-9]+$ && $2 =~ ^[0-9]+$ ]]
mkdir -p /etc/opsirra
generate /etc/opsirra/database-probe
chgrp -R 10001 core
chgrp -R "$1" pg
chgrp -R "$2" my
