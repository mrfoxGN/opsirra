package com.opsirra.investigation.internal;

import com.opsirra.investigation.*;
import com.opsirra.investigation.Execution.Failure;
import com.opsirra.investigation.Investigation.Id;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import static com.opsirra.investigation.Investigations.Status.*;

@Service
final class InvestigationStore implements Investigations {
    private final JdbcClient db;
    private final TransactionTemplate transactions;
    private final ExecutionHistory history;
    private final UUID owner = UUID.randomUUID();

    private final int leaseSeconds;

    InvestigationStore(JdbcClient db, TransactionTemplate transactions, ExecutionHistory history,
            @org.springframework.beans.factory.annotation.Value("${opsirra.investigation.lease-seconds:60}") int leaseSeconds) {
        if (leaseSeconds < 1 || leaseSeconds > 3600) throw new IllegalArgumentException("Invalid lease");
        this.leaseSeconds = leaseSeconds;
        this.db = db;
        this.transactions = transactions;
        this.history = history;
    }

    Duration renewalInterval() { return Duration.ofSeconds(leaseSeconds).dividedBy(3); }

    public Run create(UUID requestId, Investigation context) {
        return transactions.execute(tx -> {
            db.sql("""
                    insert into investigation(id,request_id,correlation_id,incident_id,service_id,environment,
                        window_start,window_end,deadline) values (?,?,?,?,?,?,?,?,?)
                    on conflict do nothing
                    """).params(context.id().value(),requestId,context.correlationId(),context.incidentId(),
                    context.serviceId(),context.environment(),Timestamp.from(context.windowStart()),
                    Timestamp.from(context.windowEnd()),Timestamp.from(context.deadline())).update();
            // A racing insert may hit either unique index first. Resolve only by request ID.
            var existing = db.sql("select * from investigation where request_id=?").param(requestId)
                    .query(InvestigationStore::read).optional().orElseThrow(() ->
                            new IllegalArgumentException("Investigation ID already belongs to another request"));
            if (!sameScope(existing.context(),context))
                throw new IllegalArgumentException("Request identity already used for another scope");
            return existing;
        });
    }

    // Match PostgreSQL's microsecond precision. A retried creation may propose a fresh run ID.
    private static boolean sameScope(Investigation a, Investigation b) {
        return a.correlationId().equals(b.correlationId()) && a.incidentId().equals(b.incidentId())
                && a.serviceId().equals(b.serviceId()) && a.environment().equals(b.environment())
                && a.windowStart().equals(micros(b.windowStart())) && a.windowEnd().equals(micros(b.windowEnd()))
                && a.deadline().equals(micros(b.deadline()));
    }

    private static Instant micros(Instant time) {
        return time.plusNanos(500).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    public Run get(Id id) {
        return db.sql("select * from investigation where id=?").param(id.value())
                .query(InvestigationStore::read).optional().orElseThrow();
    }

    public Run start(Id id) {
        return transition(db.sql("""
                update investigation set status='RUNNING', started_at=clock_timestamp(), owner_id=?,
                    lease_until=clock_timestamp()+make_interval(secs => ?)
                where id=? and status='PENDING' and deadline>clock_timestamp() returning *
                """).params(owner,leaseSeconds,id.value()));
    }

    Run expirePendingOrRead(Id id) {
        return db.sql("""
                update investigation set status='TIMED_OUT', failure='DEADLINE', completed_at=clock_timestamp()
                where id=? and status='PENDING' and deadline<=clock_timestamp() returning *
                """).param(id.value()).query(InvestigationStore::read).optional().orElseGet(() -> get(id));
    }

    // A deadline can pass while renewal is waiting for the row lock. Only a still-valid
    // local claim may be closed in that case. Expired leases require explicit recovery.
    Run timeoutOwnedOrRead(Id id) {
        return db.sql("""
                update investigation set status='TIMED_OUT', failure='DEADLINE', completed_at=clock_timestamp(),
                    owner_id=null, lease_until=null
                where id=? and status='RUNNING' and owner_id=? and lease_until>clock_timestamp()
                    and deadline<=clock_timestamp() returning *
                """).params(id.value(),owner).query(InvestigationStore::read).optional().orElseGet(() -> get(id));
    }

    public Run renew(Id id) {
        return transition(db.sql("""
                update investigation set lease_until=clock_timestamp()+make_interval(secs => ?)
                where id=? and status='RUNNING' and owner_id=? and lease_until>clock_timestamp()
                    and deadline>clock_timestamp() returning *
                """).params(leaseSeconds,id.value(),owner));
    }

    public Run recover(Id id) {
        return transition(db.sql("""
                update investigation set status='INTERRUPTED', failure='OWNER_LOST', completed_at=clock_timestamp(),
                    owner_id=null, lease_until=null
                where id=? and status='RUNNING' and lease_until<=clock_timestamp() returning *
                """).param(id.value()));
    }

    static final class ClaimConflict extends IllegalStateException {
        ClaimConflict() { super("Invalid transition or inactive owner"); }
    }

    private static Run transition(JdbcClient.StatementSpec statement) {
        return statement.query(InvestigationStore::read).optional()
                .orElseThrow(ClaimConflict::new);
    }

    public void record(Execution.Result result) {
        underClaim(result.request().context(), () -> history.append(result));
    }

    void checkpoint(Investigation context, int ordinal, Decision decision) {
        underClaim(context, () -> history.checkpoint(context.id(), owner, ordinal, decision));
    }

    public <T extends Decision> List<T> decisions(Id id, Class<T> type) {
        return history.decisions(id,type);
    }

    private void underClaim(Investigation context, Runnable append) {
        transactions.executeWithoutResult(tx -> {
            var current = db.sql("""
                    select * from investigation where id=? and status='RUNNING' and owner_id=?
                        and lease_until>clock_timestamp() for update
                    """).params(context.id().value(),owner).query(InvestigationStore::read).optional()
                    .orElseThrow(ClaimConflict::new);
            if (!sameScope(current.context(),context)) throw new IllegalArgumentException("Context mismatch");
            append.run();
        });
    }

    public List<Recorded> history(Id id) { return history.list(id); }

    public Run finish(Id id, Status status, Failure failure) {
        Objects.requireNonNull(failure);
        boolean valid = switch (status) {
            case COMPLETED -> failure == Failure.NONE;
            case PARTIAL -> failure != Failure.NONE && failure != Failure.OWNER_LOST;
            case CANCELLED -> failure == Failure.CANCELLED;
            case TIMED_OUT -> failure == Failure.DEADLINE;
            case FAILED -> failure != Failure.NONE && failure != Failure.DEADLINE
                    && failure != Failure.CANCELLED && failure != Failure.OWNER_LOST;
            default -> false;
        };
        if (!valid) throw new IllegalArgumentException("Invalid terminal outcome");
        boolean pendingAllowed = status == CANCELLED || status == TIMED_OUT;
        return transactions.execute(tx -> {
            db.sql("select id from investigation where id=? for update").param(id.value()).query(UUID.class).single();
            history.validateOutcome(id,status);
            return transition(db.sql("""
                    update investigation set status=?, failure=?, completed_at=clock_timestamp(),
                        owner_id=null, lease_until=null where id=? and
                        ((status='PENDING' and ?) or (status='RUNNING' and owner_id=? and lease_until>clock_timestamp()))
                    returning *
                    """).params(status.name(),failure.name(),id.value(),pendingAllowed,owner));
        });
    }

    private static Instant time(ResultSet rs, String name) throws SQLException {
        var timestamp = rs.getTimestamp(name);
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Run read(ResultSet rs, int index) throws SQLException {
        var context = new Investigation(new Id(rs.getObject("id",UUID.class)),rs.getObject("correlation_id",UUID.class),
                rs.getObject("incident_id",UUID.class),rs.getObject("service_id",UUID.class),rs.getString("environment"),
                time(rs,"window_start"),time(rs,"window_end"),time(rs,"deadline"));
        return new Run(rs.getObject("request_id",UUID.class),context,Status.valueOf(rs.getString("status")),
                Failure.valueOf(rs.getString("failure")),time(rs,"created_at"),time(rs,"started_at"),
                time(rs,"completed_at"),time(rs,"lease_until"));
    }
}
