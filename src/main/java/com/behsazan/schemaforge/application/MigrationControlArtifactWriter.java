package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactPaths;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.UniqueKey;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.migration.ColumnChange;
import com.behsazan.schemaforge.migration.TableMigrationPlan;
import com.behsazan.schemaforge.migration.TableObjectChange;
import com.behsazan.schemaforge.migration.TableObjectChangeKind;
import com.behsazan.schemaforge.migration.TableObjectType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Oracle-first, fail-closed companion artifacts derived from exactly the same TableMigrationPlan
 * used for the Flyway migration. Never writes into a Flyway location.
 *
 * <p>Precheck/Postcheck contain only static read-only SELECTs. Review is comment-only. Metadata
 * queries are diagnostic and do NOT certify parity or authorize the executable migration.</p>
 */
public final class MigrationControlArtifactWriter {
    private static final String PRODUCER = "MigrationControlArtifactWriter";
    private static final Pattern ORACLE_VIRTUAL_UTC = Pattern.compile(
            "(?i)^SYS_EXTRACT_UTC\\(\\s*([A-Za-z][A-Za-z0-9_$#]*)\\s*\\)$");

    public void write(Path root, ArtifactGenerationContext context, TableMigrationPlan plan,
                      String migrationStatus, String blockReason, String migrationPath,
                      String migrationSql, MigrationControlAssessment assessment) throws IOException {
        Objects.requireNonNull(root);
        Objects.requireNonNull(context);
        Objects.requireNonNull(plan);
        Objects.requireNonNull(assessment);
        if (plan.platform() != DatabasePlatform.ORACLE || plan.empty()) return;
        String table = plan.desiredTable().qualifiedName().toString();
        String safe = table.replaceAll("[^A-Za-z0-9_.-]", "_");
        Path directory = root.resolve("reports/migration-controls/oracle");
        Path precheck = directory.resolve(safe + ".precheck.sql");
        Path review = directory.resolve(safe + ".review.sql");
        Path postcheck = directory.resolve(safe + ".postcheck.sql");
        Files.createDirectories(directory);
        String precheckText = precheck(plan, migrationStatus, blockReason);
        String postcheckText = postcheck(plan, migrationStatus);
        String reviewText = review(plan, migrationStatus, blockReason, migrationPath, migrationSql);
        assertOnlySelectStatements(precheckText);
        assertOnlySelectStatements(postcheckText);
        if (reviewText.lines().anyMatch(line -> !line.isBlank() && !line.startsWith("--"))) {
            throw new IllegalStateException("Review SQL must be fully commented");
        }
        Files.writeString(precheck, precheckText, StandardCharsets.UTF_8);
        Files.writeString(review, reviewText, StandardCharsets.UTF_8);
        Files.writeString(postcheck, postcheckText, StandardCharsets.UTF_8);
        register(root, context, table, precheck);
        register(root, context, table, review);
        register(root, context, table, postcheck);
        assessment.record(plan, migrationStatus, blockReason, migrationPath,
                ArtifactPaths.relative(root, precheck), ArtifactPaths.relative(root, review),
                ArtifactPaths.relative(root, postcheck));
    }

    private static void register(Path root, ArtifactGenerationContext context,
                                 String table, Path file) {
        context.ledger().generated(context, ArtifactType.ISSUE_REPORT, DatabasePlatform.ORACLE,
                "migration-control:" + table + ":" + file.getFileName(),
                ArtifactPaths.relative(root, file), "application/sql", PRODUCER);
    }

    private static String precheck(TableMigrationPlan plan, String status, String blockReason) {
        StringBuilder result = new StringBuilder(header(plan, "PRECHECK", status));
        String schema = schema(plan);
        String table = table(plan);
        String qualified = qualified(plan);
        result.append("-- READ ONLY. Inspect every result before authorizing any DDL.\n")
                .append("-- The results describe the live database at execution time, not the generation snapshot.\n")
                .append("SELECT COUNT(*) AS TABLE_ROW_COUNT FROM ").append(qualified).append(";\n\n")
                .append("SELECT COLUMN_NAME, DATA_TYPE, VIRTUAL_COLUMN, NULLABLE\n")
                .append("FROM ALL_TAB_COLS WHERE OWNER = '").append(schema)
                .append("' AND TABLE_NAME = '").append(table).append("'\n")
                .append("ORDER BY COLUMN_ID;\n\n")
                .append("SELECT CONSTRAINT_NAME, CONSTRAINT_TYPE, STATUS, VALIDATED\n")
                .append("FROM ALL_CONSTRAINTS WHERE OWNER = '").append(schema)
                .append("' AND TABLE_NAME = '").append(table).append("'\n")
                .append("ORDER BY CONSTRAINT_NAME;\n\n")
                .append("SELECT INDEX_NAME, UNIQUENESS, TABLESPACE_NAME, STATUS\n")
                .append("FROM ALL_INDEXES WHERE TABLE_OWNER = '").append(schema)
                .append("' AND TABLE_NAME = '").append(table).append("'\n")
                .append("ORDER BY INDEX_NAME;\n\n");
        for (ColumnChange change : plan.columnChanges()) {
            result.append("-- TARGET COLUMN CHANGE: ").append(change.kind()).append(' ')
                    .append(change.columnName().normalized()).append(" RISK=").append(change.risk()).append('\n');
        }
        for (TableObjectChange change : plan.objectChanges()) {
            result.append("-- TARGET OBJECT CHANGE: ").append(change.kind()).append(' ')
                    .append(change.objectType()).append(' ')
                    .append(change.objectName() == null ? "(unnamed)" : change.objectName().normalized())
                    .append(" RISK=").append(change.risk()).append('\n');
        }
        appendStatusChecks(result, plan, false, status);
        if ("BLOCKED".equals(status) && (blockReason == null
                || !blockReason.startsWith("MIGRATION_APPROVAL_REQUIRED:"))) {
            result.append("-- BLOCKED: duplicate-group SQL is not emitted for an incompatible target model.\n");
        } else {
            // Approval hold does not make the target incompatible. Keep the
            // read-only evidence that helps DBA evaluate the proposed unique key.
            appendDuplicateGroupChecks(result, plan);
        }
        result.append("-- DBA PRECONDITIONS: confirm privileges, tablespace quota, active workload,\n")
                .append("-- COMPATIBLE for identifier length, cross-table FK dependencies, and deployment window.\n");
        return result.toString();
    }

    private static void appendDuplicateGroupChecks(StringBuilder out, TableMigrationPlan plan) {
        for (TableObjectChange change : plan.objectChanges()) {
            if (change.objectType() != TableObjectType.UNIQUE_KEY
                    || (change.kind() != TableObjectChangeKind.ADD
                        && change.kind() != TableObjectChangeKind.REPLACE)
                    || !(change.after() instanceof UniqueKey uniqueKey)) continue;
            List<String> keyExpressions = new ArrayList<>();
            boolean supported = true;
            for (Identifier keyColumn : uniqueKey.columns()) {
                String expression = existingOrVirtualUtcExpression(plan, keyColumn);
                if (expression == null) {
                    supported = false;
                    break;
                }
                keyExpressions.add(expression);
            }
            out.append("\n-- UNIQUE CANDIDATE: ")
                    .append(uniqueKey.name() == null ? "(unnamed)" : uniqueKey.name().normalized())
                    .append('\n');
            if (!supported) {
                out.append("-- MANUAL REVIEW: duplicate check omitted because a key column does not\n")
                        .append("-- exist yet or its generated expression is not in the safe SQL whitelist.\n");
                continue;
            }
            out.append("-- ADVISORY ONLY: NULL semantics may cause conservative false positives.\n")
                    .append("SELECT COUNT(*) AS DUPLICATE_GROUPS FROM (\n")
                    .append("  SELECT ").append(String.join(", ", keyExpressions)).append("\n")
                    .append("  FROM ").append(qualified(plan)).append("\n")
                    .append("  GROUP BY ").append(String.join(", ", keyExpressions)).append("\n")
                    .append("  HAVING COUNT(*) > 1\n")
                    .append(");\n");
        }
    }

    private static String existingOrVirtualUtcExpression(TableMigrationPlan plan, Identifier column) {
        if (plan.liveTable().findColumn(column.value()).isPresent()) return column.normalized();
        Column desired = plan.desiredTable().findColumn(column.value()).orElse(null);
        if (desired == null || !desired.generated()) return null;
        Matcher matcher = ORACLE_VIRTUAL_UTC.matcher(desired.generatedExpression());
        if (!matcher.matches()) return null;
        String referenced = matcher.group(1).toUpperCase(Locale.ROOT);
        if (plan.liveTable().findColumn(referenced).isEmpty()) return null;
        return "SYS_EXTRACT_UTC(" + referenced + ")";
    }

    private static String postcheck(TableMigrationPlan plan, String status) {
        String schema = schema(plan);
        String table = table(plan);
        StringBuilder result = new StringBuilder(header(plan, "POSTCHECK", status));
        result.append("-- READ ONLY. Run after DBA-approved DDL.\n")
                .append("-- Re-run SchemaForge Schema Parity after changes; these checks are not full parity.\n")
                .append("SELECT COLUMN_NAME, DATA_TYPE, VIRTUAL_COLUMN, NULLABLE\n")
                .append("FROM ALL_TAB_COLS WHERE OWNER = '").append(schema)
                .append("' AND TABLE_NAME = '").append(table).append("'\n")
                .append("ORDER BY COLUMN_ID;\n\n")
                .append("SELECT CONSTRAINT_NAME, CONSTRAINT_TYPE, STATUS, VALIDATED\n")
                .append("FROM ALL_CONSTRAINTS WHERE OWNER = '").append(schema)
                .append("' AND TABLE_NAME = '").append(table).append("'\n")
                .append("ORDER BY CONSTRAINT_NAME;\n\n")
                .append("SELECT INDEX_NAME, UNIQUENESS, TABLESPACE_NAME, STATUS\n")
                .append("FROM ALL_INDEXES WHERE TABLE_OWNER = '").append(schema)
                .append("' AND TABLE_NAME = '").append(table).append("'\n")
                .append("ORDER BY INDEX_NAME;\n");
        for (ColumnChange change : plan.columnChanges()) {
            result.append("-- EXPECTED COLUMN AFTER CHANGE: ").append(change.kind())
                    .append(' ').append(change.columnName().normalized()).append('\n');
        }
        for (TableObjectChange change : plan.objectChanges()) {
            result.append("-- EXPECTED OBJECT AFTER CHANGE: ").append(change.kind()).append(' ')
                    .append(change.objectType()).append(' ')
                    .append(change.objectName() == null ? "(unnamed)" : change.objectName().normalized())
                    .append('\n');
        }
        result.append("-- APPLIED_CHANGE_POSTCHECK: only an emitted Migration can have applied changes.\n")
                .append("-- DESIRED_SCHEMA_PARITY_CHECK: not inferred; run a new metadata diff.\n");
        appendStatusChecks(result, plan, true, status);
        result.append("-- POSTCHECK DOES NOT CERTIFY ZERO DRIFT. Inspect all deferred changes\n")
                .append("-- and compare a fresh Oracle Metadata snapshot against the same EA model.\n");
        return result.toString();
    }

    /**
     * Applied-change checks follow the actually released migration, NOT the entire
     * desired model. Unreleased changes are explicitly DEFERRED_NOT_EXECUTED and
     * are not mislabeled MISMATCH. This remains observational, not approval.
     */
    private static void appendStatusChecks(StringBuilder sql, TableMigrationPlan plan,
                                           boolean after, String migrationStatus) {
        String owner = schema(plan);
        String table = table(plan);
        sql.append("\n-- FOCUSED ").append(after ? "POSTCHANGE" : "PRECHANGE")
                .append(" CHECKS (EXPECTED vs ACTUAL, NOT FULL PARITY)\n");
        for (ColumnChange change : plan.columnChanges()) {
            boolean add = "ADD_COLUMN".equals(change.kind().name());
            boolean drop = "DROP_COLUMN".equals(change.kind().name());
            if (!add && !drop) continue;
            int expected = after == add ? 1 : 0;
            String column = change.columnName().normalized();
            if (after && ("BLOCKED".equals(migrationStatus)
                    || change.risk() != com.behsazan.schemaforge.migration.MigrationRisk.SAFE)) {
                appendDeferred(sql, "COLUMN:" + column, change.kind().name());
                continue;
            }
            String virtual = after && add && change.after() != null && change.after().generated()
                    ? " AND MAX(VIRTUAL_COLUMN) = 'YES'" : "";
            sql.append("-- COLUMN: ").append(column).append(" CHANGE=").append(change.kind())
                    .append(" EXPECTED_COUNT=").append(expected).append('\n')
                    .append("SELECT 'COLUMN:").append(column).append("' AS CHECK_OBJECT, ")
                    .append("CASE WHEN COUNT(*) = ").append(expected).append(virtual)
                    .append(" THEN 'MATCH' ELSE 'MISMATCH' END AS CHECK_STATUS\n")
                    .append("FROM ALL_TAB_COLS WHERE OWNER = '").append(owner)
                    .append("' AND TABLE_NAME = '").append(table)
                    .append("' AND COLUMN_NAME = '").append(column).append("';\n");
        }
        for (TableObjectChange change : plan.objectChanges()) {
            boolean add = change.kind() == TableObjectChangeKind.ADD;
            boolean drop = change.kind() == TableObjectChangeKind.DROP;
            if ((!add && !drop) || change.objectName() == null) continue;
            int expected = after == add ? 1 : 0;
            String name = change.objectName().normalized();
            if (after && ("BLOCKED".equals(migrationStatus)
                    || change.risk() != com.behsazan.schemaforge.migration.MigrationRisk.SAFE)) {
                appendDeferred(sql, change.objectType() + ":" + name, change.kind().name());
                continue;
            }
            boolean index = change.objectType() == TableObjectType.INDEX;
            String catalog = index ? "ALL_INDEXES" : "ALL_CONSTRAINTS";
            String ownerColumn = index ? "TABLE_OWNER" : "OWNER";
            String nameColumn = index ? "INDEX_NAME" : "CONSTRAINT_NAME";
            String valid = after && add
                    ? (index ? " AND MAX(STATUS) = 'VALID'"
                    : " AND MAX(STATUS) = 'ENABLED' AND MAX(VALIDATED) = 'VALIDATED'") : "";
            sql.append("-- OBJECT: ").append(name).append(" TYPE=").append(change.objectType())
                    .append(" CHANGE=").append(change.kind()).append(" EXPECTED_COUNT=")
                    .append(expected).append('\n')
                    .append("SELECT '").append(change.objectType()).append(':').append(name)
                    .append("' AS CHECK_OBJECT, CASE WHEN COUNT(*) = ").append(expected)
                    .append(valid).append(" THEN 'MATCH' ELSE 'MISMATCH' END AS CHECK_STATUS\n")
                    .append("FROM ").append(catalog).append(" WHERE ").append(ownerColumn)
                    .append(" = '").append(owner).append("' AND TABLE_NAME = '")
                    .append(table).append("' AND ").append(nameColumn).append(" = '")
                    .append(name).append("';\n");
        }
    }

    private static void appendDeferred(StringBuilder sql, String object, String change) {
        sql.append("-- DEFERRED_NOT_EXECUTED: ").append(object)
                .append(" CHANGE=").append(change)
                .append(" (no executable DDL was released for this change)\n")
                .append("SELECT '").append(object)
                .append("' AS CHECK_OBJECT, 'DEFERRED_NOT_EXECUTED' AS CHECK_STATUS FROM DUAL;\n");
    }

    private static String review(TableMigrationPlan plan, String status, String reason,
                                 String migrationPath, String migrationSql) {
        StringBuilder result = new StringBuilder(header(plan, "REVIEW_ONLY", status));
        result.append("-- NO EXECUTABLE SQL. NOT A FLYWAY MIGRATION.\n")
                .append("-- MIGRATION_STATUS: ").append(clean(status)).append('\n')
                .append("-- MIGRATION_REASON: ").append(clean(reason)).append('\n')
                .append("-- MIGRATION_PATH: ").append(clean(migrationPath)).append('\n')
                .append("-- HIGHEST_RISK: ").append(plan.highestRisk()).append('\n')
                .append("-- REVIEW_CHANGES: ").append(plan.count(com.behsazan.schemaforge.migration.MigrationRisk.REVIEW)).append('\n')
                .append("-- DESTRUCTIVE_CHANGES: ").append(plan.count(com.behsazan.schemaforge.migration.MigrationRisk.DESTRUCTIVE)).append('\n');
        for (ColumnChange change : plan.columnChanges()) {
            result.append("-- DRIFT: COLUMN ").append(change.kind()).append(' ')
                    .append(change.columnName().normalized()).append(" RISK=").append(change.risk())
                    .append(" REASON=").append(clean(change.rationale())).append('\n');
        }
        for (TableObjectChange change : plan.objectChanges()) {
            result.append("-- DRIFT: ").append(change.objectType()).append(' ').append(change.kind())
                    .append(' ').append(change.objectName() == null ? "(unnamed)" : change.objectName().normalized())
                    .append(" RISK=").append(change.risk())
                    .append(" REASON=").append(clean(change.rationale())).append('\n');
        }
        if (plan.tableDescriptionChanged()) result.append("-- DRIFT: TABLE ALTER_DESCRIPTION SAFE\n");
        result.append("-- Any executable migration requires separate DBA review, approval and change control.\n")
                .append("-- The Review file itself is strictly comment-only.\n");
        if (migrationSql != null && !migrationSql.isBlank()) {
            result.append("-- PROPOSED MIGRATION SNAPSHOT (EVERY LINE COMMENTED):\n");
            for (String line : migrationSql.split("\\R", -1)) {
                result.append("-- | ").append(clean(line)).append('\n');
            }
        }
        return result.toString();
    }

    private static String header(TableMigrationPlan plan, String role, String status) {
        return "-- SchemaForge Unified Migration Controls v1\n"
                + "-- ROLE: " + role + "\n"
                + "-- PLATFORM: " + plan.platform() + "\n"
                + "-- TABLE: " + plan.desiredTable().qualifiedName() + "\n"
                + "-- SOURCE: SAME_TABLE_MIGRATION_PLAN_AS_FLYWAY\n"
                + "-- MIGRATION_STATUS: " + clean(status) + "\n"
                + "-- NOT AN EXECUTION APPROVAL; DATABASE WRITES=0\n\n";
    }

    private static String schema(TableMigrationPlan plan) {
        return plan.desiredTable().qualifiedName().schemaName()
                .orElseThrow(() -> new IllegalArgumentException("Oracle control requires schema-qualified table"))
                .normalized();
    }

    private static String table(TableMigrationPlan plan) {
        return plan.desiredTable().qualifiedName().name().normalized();
    }

    private static String qualified(TableMigrationPlan plan) { return schema(plan) + "." + table(plan); }

    private static String clean(String value) {
        if (value == null) return "";
        return value.replace('\r', ' ').replace('\n', ' ')
                .replace('\u2028', ' ').replace('\u2029', ' ')
                .replace('\0', ' ').trim();
    }

    /** Protect the read-only artifact contract even if a future template is edited. */
    static void assertOnlySelectStatements(String sql) {
        String executable = sql.lines()
                .filter(line -> !line.isBlank() && !line.stripLeading().startsWith("--"))
                .reduce("", (left, right) -> left + "\n" + right).strip();
        if (executable.isEmpty()) throw new IllegalStateException("read-only SQL has no SELECT");
        String[] statements = executable.split(";", -1);
        for (int i = 0; i < statements.length; i++) {
            String statement = statements[i].strip();
            if (statement.isEmpty()) continue;
            if (!statement.regionMatches(true, 0, "SELECT ", 0, 7)) {
                throw new IllegalStateException("non-SELECT statement in read-only migration control");
            }
            if (statement.contains("--") || statement.contains("/*") || statement.contains("*/")) {
                throw new IllegalStateException("comment syntax inside SELECT text is not permitted");
            }
        }
    }
}
