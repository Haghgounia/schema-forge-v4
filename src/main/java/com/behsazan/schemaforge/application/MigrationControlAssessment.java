package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.migration.MigrationRisk;
import com.behsazan.schemaforge.migration.TableMigrationPlan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Request-scoped evidence linking one Diff plan to Migration, Precheck, Review and Postcheck. */
public final class MigrationControlAssessment {
    public static final String CONTRACT = "schemaforge-unified-migration-controls/v2";
    private final DatabasePlatform platform;
    private final List<Entry> entries = new ArrayList<>();

    public MigrationControlAssessment(DatabasePlatform platform) {
        this.platform = Objects.requireNonNull(platform);
    }

    public DatabasePlatform platform() { return platform; }
    public List<Entry> entries() { return List.copyOf(entries); }

    public record Entry(String table, String planFingerprint, String migrationStatus,
                        String migrationReason, String highestRisk, boolean approvalRequired,
                        int safeChanges, int reviewChanges, int destructiveChanges,
                        String migrationPath, String precheckPath, String reviewPath,
                        String postcheckPath) {
        public Map<String, Object> manifestValue() {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("table", table);
            value.put("planFingerprint", planFingerprint);
            value.put("migrationStatus", migrationStatus);
            value.put("migrationReason", migrationReason);
            value.put("highestRisk", highestRisk);
            value.put("approvalRequired", approvalRequired);
            value.put("executionAuthorized", false);
            value.put("flywayArtifactReleased", !migrationPath.isBlank());
            value.put("approvalGate", migrationReason.startsWith("MIGRATION_APPROVAL_REQUIRED:")
                    ? "BLOCKED_PENDING_DBA_APPROVAL" : ("BLOCKED".equals(migrationStatus)
                    ? "BLOCKED_OTHER_CAUSE" : "NOT_REQUIRED"));
            value.put("postcheckScope", "EMITTED_MIGRATION_CHANGES_ONLY");
            value.put("safeChanges", safeChanges);
            value.put("reviewChanges", reviewChanges);
            value.put("destructiveChanges", destructiveChanges);
            Map<String, String> paths = new LinkedHashMap<>();
            if (!migrationPath.isBlank()) paths.put("migration", migrationPath);
            paths.put("precheck", precheckPath);
            paths.put("review", reviewPath);
            paths.put("postcheck", postcheckPath);
            value.put("paths", paths);
            return value;
        }
    }

    void record(TableMigrationPlan plan, String status, String reason, String migration,
                String precheck, String review, String postcheck) {
        if (plan.platform() != platform) throw new IllegalArgumentException("plan platform mismatch");
        if (plan.empty()) throw new IllegalArgumentException("empty plan has no migration controls");
        String table = plan.desiredTable().qualifiedName().toString();
        if (entries.stream().anyMatch(entry -> entry.table().equals(table))) {
            throw new IllegalArgumentException("duplicate migration control table: " + table);
        }
        int safe = Math.toIntExact(plan.count(MigrationRisk.SAFE));
        int reviewCount = Math.toIntExact(plan.count(MigrationRisk.REVIEW));
        int destructive = Math.toIntExact(plan.count(MigrationRisk.DESTRUCTIVE));
        entries.add(new Entry(table, fingerprint(plan), status, reason == null ? "" : reason,
                plan.highestRisk().name(), reviewCount > 0 || destructive > 0 || "BLOCKED".equals(status),
                safe, reviewCount, destructive, migration == null ? "" : migration,
                precheck, review, postcheck));
    }

    private static String fingerprint(TableMigrationPlan plan) {
        StringBuilder source = new StringBuilder(plan.platform().name()).append('|')
                .append(plan.desiredTable().qualifiedName()).append('|');
        plan.columnChanges().forEach(change -> source.append("C|").append(change.kind())
                .append('|').append(change.columnName().normalized()).append('|').append(change.risk())
                .append('|').append(change.rationale()).append('\n'));
        plan.objectChanges().forEach(change -> source.append("O|").append(change.objectType())
                .append('|').append(change.kind()).append('|')
                .append(change.objectName() == null ? "" : change.objectName().normalized())
                .append('|').append(change.risk()).append('|').append(change.rationale()).append('\n'));
        source.append("DESCRIPTION|").append(plan.tableDescriptionChanged());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public Map<String, Object> manifestValue() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contract", CONTRACT);
        result.put("scope", "EXISTING_REQUESTED_TABLES_WITH_DETECTED_MIGRATION_DIFF");
        result.put("coverage", platform == DatabasePlatform.ORACLE
                ? "ORACLE_READ_ONLY_DIAGNOSTICS_V2" : "NOT_IMPLEMENTED");
        result.put("approvalPolicy", "BLOCK_ENTIRE_PLAN_WHEN_REVIEW_OR_DESTRUCTIVE");
        result.put("postcheckContract", "APPLIED_CHANGE_VS_DEFERRED_V2");
        result.put("wholeSchemaParity", "NOT_EVALUATED");
        result.put("sequenceMetadataParity", "NOT_EVALUATED");
        result.put("executionAuthorized", false);
        result.put("planCount", entries.size());
        result.put("approvalRequiredPlans", entries.stream().filter(Entry::approvalRequired).count());
        result.put("blockedMigrations", entries.stream()
                .filter(entry -> "BLOCKED".equals(entry.migrationStatus())).count());
        result.put("plans", entries.stream().map(Entry::manifestValue).toList());
        return result;
    }
}
