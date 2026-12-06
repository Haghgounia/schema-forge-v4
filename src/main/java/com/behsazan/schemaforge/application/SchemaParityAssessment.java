package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.migration.ColumnChange;
import com.behsazan.schemaforge.migration.TableMigrationPlan;
import com.behsazan.schemaforge.migration.TableObjectChange;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Request-local evidence of table-level drift, deliberately independent of SQL renderability.
 * A clean result refers only to the migration diff scope; it is never a whole-schema audit.
 */
public final class SchemaParityAssessment {
    public static final String CONTRACT = "schemaforge-schema-parity/v1";
    public static final String SCOPE = "REQUESTED_MODEL_TABLES";
    public static final String COVERAGE = "TABLE_MIGRATION_DIFF_ONLY";

    public enum DriftStatus {
        NO_DETECTED_DIFF, DRIFT_DETECTED, LIVE_TABLE_MISSING, NOT_EVALUATED
    }

    public record Difference(String objectType, String changeKind, String name,
                             String risk, String rationale) {
        public Difference {
            objectType = Objects.requireNonNull(objectType);
            changeKind = Objects.requireNonNull(changeKind);
            name = name == null ? "(unnamed)" : name;
            risk = Objects.requireNonNull(risk);
            rationale = rationale == null ? "" : rationale;
        }

        public Map<String, Object> manifestValue() {
            return Map.of("objectType", objectType, "changeKind", changeKind,
                    "name", name, "risk", risk, "rationale", rationale);
        }
    }

    public record TableResult(String logicalName, DriftStatus driftStatus,
                              String migrationStatus, String migrationReason,
                              List<Difference> differences) {
        public TableResult {
            logicalName = Objects.requireNonNull(logicalName);
            driftStatus = Objects.requireNonNull(driftStatus);
            migrationStatus = Objects.requireNonNull(migrationStatus);
            migrationReason = migrationReason == null ? "" : migrationReason;
            differences = differences == null ? List.of() : List.copyOf(differences);
        }

        public Map<String, Object> manifestValue() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("table", logicalName);
            result.put("driftStatus", driftStatus.name());
            result.put("migrationStatus", migrationStatus);
            result.put("migrationReason", migrationReason);
            result.put("changeCount", differences.size());
            result.put("changes", differences.stream().map(Difference::manifestValue).toList());
            return result;
        }
    }

    private final DatabasePlatform platform;
    private final int requestedTables;
    private final Map<String, TableResult> results = new LinkedHashMap<>();

    public SchemaParityAssessment(DatabasePlatform platform, int requestedTables) {
        this.platform = Objects.requireNonNull(platform);
        if (requestedTables < 0) throw new IllegalArgumentException("requestedTables must not be negative");
        this.requestedTables = requestedTables;
    }

    public DatabasePlatform platform() { return platform; }
    public int requestedTables() { return requestedTables; }
    public int recordedTables() { return results.size(); }
    public List<TableResult> tables() { return List.copyOf(results.values()); }

    public void recordPlan(String logicalName, TableMigrationPlan plan,
                           String migrationStatus, String migrationReason) {
        Objects.requireNonNull(plan);
        List<Difference> evidence = new ArrayList<>();
        for (ColumnChange change : plan.columnChanges()) {
            evidence.add(new Difference("COLUMN", change.kind().name(), change.columnName().value(),
                    change.risk().name(), change.rationale()));
        }
        for (TableObjectChange change : plan.objectChanges()) {
            evidence.add(new Difference(change.objectType().name(), change.kind().name(),
                    change.objectName() == null ? "(unnamed)" : change.objectName().value(),
                    change.risk().name(), change.rationale()));
        }
        if (plan.tableDescriptionChanged()) {
            evidence.add(new Difference("TABLE", "ALTER_DESCRIPTION", logicalName,
                    "SAFE", "table description/comment changes"));
        }
        put(new TableResult(logicalName,
                plan.empty() ? DriftStatus.NO_DETECTED_DIFF : DriftStatus.DRIFT_DETECTED,
                migrationStatus, migrationReason, evidence));
    }

    public void recordMissing(String logicalName, String migrationStatus, String reason) {
        put(new TableResult(logicalName, DriftStatus.LIVE_TABLE_MISSING,
                migrationStatus, reason, List.of()));
    }

    public void recordNotEvaluated(String logicalName, String migrationStatus, String reason) {
        put(new TableResult(logicalName, DriftStatus.NOT_EVALUATED,
                migrationStatus, reason, List.of()));
    }

    private void put(TableResult result) {
        if (results.putIfAbsent(result.logicalName(), result) != null) {
            throw new IllegalStateException("Duplicate schema parity table: " + result.logicalName());
        }
    }

    public long count(DriftStatus status) {
        return tables().stream().filter(item -> item.driftStatus() == status).count();
    }

    public long blockedMigrations() {
        return tables().stream().filter(item -> "BLOCKED".equals(item.migrationStatus())).count();
    }

    public String status() {
        if (count(DriftStatus.DRIFT_DETECTED) > 0 || count(DriftStatus.LIVE_TABLE_MISSING) > 0) {
            return "DRIFT_DETECTED";
        }
        if (recordedTables() != requestedTables || count(DriftStatus.NOT_EVALUATED) > 0) {
            return "NOT_FULLY_EVALUATED";
        }
        return "NO_DETECTED_DIFF_IN_SCOPE";
    }

    public Map<String, Object> manifestValue() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contract", CONTRACT);
        result.put("scope", SCOPE);
        result.put("coverage", COVERAGE);
        result.put("wholeSchemaParity", "NOT_EVALUATED");
        result.put("sequenceMetadataParity", "NOT_EVALUATED");
        result.put("tablesOutsideModel", "NOT_INVENTORIED");
        result.put("status", status());
        result.put("zeroDriftInScope", "NO_DETECTED_DIFF_IN_SCOPE".equals(status()));
        result.put("requestedTables", requestedTables);
        result.put("recordedTables", recordedTables());
        result.put("matchedTables", count(DriftStatus.NO_DETECTED_DIFF));
        result.put("driftedTables", count(DriftStatus.DRIFT_DETECTED));
        result.put("missingLiveTables", count(DriftStatus.LIVE_TABLE_MISSING));
        result.put("notEvaluatedTables", requestedTables - recordedTables() + count(DriftStatus.NOT_EVALUATED));
        result.put("blockedMigrations", blockedMigrations());
        result.put("tables", tables().stream().map(TableResult::manifestValue).toList());
        return result;
    }
}
