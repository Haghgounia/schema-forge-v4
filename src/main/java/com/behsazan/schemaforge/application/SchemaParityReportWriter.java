package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactPaths;
import com.behsazan.schemaforge.artifact.ArtifactType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/** Writes independent drift evidence and strictly comment-only review artifacts. */
public final class SchemaParityReportWriter {
    private static final String PRODUCER = "SchemaParityReportWriter";

    public void write(Path root, ArtifactGenerationContext context,
                      SchemaParityAssessment assessment) throws IOException {
        Objects.requireNonNull(root);
        Objects.requireNonNull(context);
        Objects.requireNonNull(assessment);
        String platform = assessment.platform().commandLineName();
        Path reportPath = root.resolve("reports/schema-parity/" + platform + ".txt");
        StringBuilder report = new StringBuilder();
        report.append("SchemaForge Schema Parity - Table Migration Diff Scope\n")
                .append("=================================================\n")
                .append("DBMS: ").append(assessment.platform()).append('\n')
                .append("STATUS: ").append(assessment.status()).append('\n')
                .append("SCOPE: ").append(SchemaParityAssessment.SCOPE).append('\n')
                .append("COVERAGE: ").append(SchemaParityAssessment.COVERAGE).append('\n')
                .append("WHOLE_SCHEMA_PARITY: NOT_EVALUATED\n")
                .append("SEQUENCE_METADATA_PARITY: NOT_EVALUATED\n")
                .append("OUT_OF_MODEL_TABLES: NOT_INVENTORIED\n")
                .append("REQUESTED_TABLES: ").append(assessment.requestedTables()).append('\n')
                .append("RECORDED_TABLES: ").append(assessment.recordedTables()).append('\n')
                .append("NO_DETECTED_DIFF: ").append(assessment.count(SchemaParityAssessment.DriftStatus.NO_DETECTED_DIFF)).append('\n')
                .append("DRIFTED: ").append(assessment.count(SchemaParityAssessment.DriftStatus.DRIFT_DETECTED)).append('\n')
                .append("LIVE_TABLE_MISSING: ").append(assessment.count(SchemaParityAssessment.DriftStatus.LIVE_TABLE_MISSING)).append('\n')
                .append("NOT_EVALUATED: ").append(assessment.requestedTables() - assessment.recordedTables()
                        + assessment.count(SchemaParityAssessment.DriftStatus.NOT_EVALUATED)).append('\n')
                .append("BLOCKED_MIGRATIONS: ").append(assessment.blockedMigrations()).append("\n\n");
        for (SchemaParityAssessment.TableResult table : assessment.tables()) {
            report.append("TABLE: ").append(clean(table.logicalName())).append('\n')
                    .append("  DRIFT_STATUS: ").append(table.driftStatus()).append('\n')
                    .append("  MIGRATION_STATUS: ").append(clean(table.migrationStatus())).append('\n')
                    .append("  MIGRATION_REASON: ").append(clean(table.migrationReason())).append('\n')
                    .append("  CHANGE_COUNT: ").append(table.differences().size()).append('\n');
            for (SchemaParityAssessment.Difference difference : table.differences()) {
                report.append("  CHANGE: ").append(clean(difference.objectType()))
                        .append(' ').append(clean(difference.changeKind()))
                        .append(' ').append(clean(difference.name()))
                        .append(" [").append(clean(difference.risk())).append("] ")
                        .append(clean(difference.rationale())).append('\n');
            }
            report.append('\n');
            if ("BLOCKED".equals(table.migrationStatus())) {
                writeBlockedReview(root, context, platform, table);
            }
        }
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, report.toString(), StandardCharsets.UTF_8);
        context.ledger().generated(context, ArtifactType.ISSUE_REPORT, null,
                "schema-parity." + platform, ArtifactPaths.relative(root, reportPath),
                "text/plain", PRODUCER);
    }

    private static void writeBlockedReview(Path root, ArtifactGenerationContext context,
                                           String platform, SchemaParityAssessment.TableResult table)
            throws IOException {
        String fileName = table.logicalName().replaceAll("[^A-Za-z0-9_.-]", "_");
        Path path = root.resolve("reports/schema-parity/" + platform + "/" + fileName + ".review.sql");
        StringBuilder sql = new StringBuilder();
        sql.append("-- SCHEMAFORGE REVIEW ONLY - NOT A FLYWAY MIGRATION\n")
                .append("-- TABLE: ").append(clean(table.logicalName())).append('\n')
                .append("-- SCHEMA_PARITY: ").append(table.driftStatus()).append('\n')
                .append("-- MIGRATION_STATUS: BLOCKED\n")
                .append("-- BLOCKING_REASON: ").append(clean(table.migrationReason())).append('\n')
                .append("-- DETECTED_CHANGE_COUNT: ").append(table.differences().size()).append('\n');
        for (SchemaParityAssessment.Difference difference : table.differences()) {
            sql.append("-- DRIFT: ").append(clean(difference.objectType())).append(' ')
                    .append(clean(difference.changeKind())).append(' ')
                    .append(clean(difference.name())).append(" RISK=")
                    .append(clean(difference.risk())).append(" REASON=")
                    .append(clean(difference.rationale())).append('\n');
        }
        sql.append("-- NO EXECUTABLE DDL OR DML IS INCLUDED.\n")
                .append("-- Resolve the blocking model/DBMS compatibility issue before planning changes.\n");
        Files.createDirectories(path.getParent());
        Files.writeString(path, sql.toString(), StandardCharsets.UTF_8);
        context.ledger().generated(context, ArtifactType.ISSUE_REPORT, null,
                "schema-parity-review:" + platform + ":" + table.logicalName(),
                ArtifactPaths.relative(root, path), "application/sql", PRODUCER);
    }

    private static String clean(String value) {
        // All dynamic SQL-report content is inside a one-line comment. Prevent newline injection.
        if (value == null) return "";
        return value.replace('\r', ' ').replace('\n', ' ')
                .replace('\u2028', ' ').replace('\u2029', ' ')
                .replace('\0', ' ').trim();
    }
}
