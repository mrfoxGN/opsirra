package com.opsirra.database.internal;

import com.opsirra.database.DatabaseCatalog.*;
import com.opsirra.database.ProviderId;
import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class Targets {
    record Entry(Target target, String profile) {}
    private final JdbcClient db;
    Targets(JdbcClient db) { this.db = db; }

    private static Target read(ResultSet rs, int index) throws SQLException {
        return new Target(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("environment"),
                new ProviderId(rs.getString("provider")), rs.getBoolean("enabled"), rs.getLong("revision"));
    }

    Target insert(Registration r) {
        return db.sql("""
                insert into database_target(id,name,environment,provider,profile_ref)
                values (?,?,?,?,?) returning *
                """).params(UUID.randomUUID(), r.name(), r.environment(), r.provider().value(), r.profileRef())
                .query(Targets::read).single();
    }

    Target enabled(UUID id, boolean enabled) {
        return db.sql("""
                update database_target set enabled=?, revision=revision+1, updated_at=now()
                where id=? returning *
                """).params(enabled, id).query(Targets::read).optional().orElseThrow();
    }

    Optional<Entry> lookup(UUID target, UUID service) {
        String sql = "select t.* from database_target t where t.id=?";
        if (service != null) sql += """
                 and exists (select 1 from service_database_binding b
                 where b.database_target_id=t.id and b.service_id=? and b.enabled)
                """;
        var statement = db.sql(sql).param(target);
        if (service != null) statement = statement.param(service);
        return statement.query((rs,i) -> new Entry(read(rs,i), rs.getString("profile_ref"))).optional();
    }

    void bind(UUID service, String environment, UUID id, Relationship relationship, boolean enabled) {
        db.sql("""
                insert into service_database_binding(service_id,environment,database_target_id,relationship,enabled)
                values (?,?,?,?,?) on conflict (service_id,database_target_id) do update
                set relationship=excluded.relationship, enabled=excluded.enabled, updated_at=now()
                """).params(service, environment, id, relationship.name(), enabled).update();
    }

    List<Binding> list(UUID service) {
        return db.sql("""
                select t.*, b.relationship, b.enabled as bound from database_target t
                join service_database_binding b on b.database_target_id=t.id
                where b.service_id=? order by t.name
                """).param(service).query((rs,i) -> new Binding(read(rs,i),
                Relationship.valueOf(rs.getString("relationship")), rs.getBoolean("bound"))).list();
    }
}
