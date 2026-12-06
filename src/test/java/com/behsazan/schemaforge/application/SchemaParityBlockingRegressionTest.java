package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactNamingPolicy;
import com.behsazan.schemaforge.artifact.ArtifactOrigin;
import com.behsazan.schemaforge.artifact.ArtifactStatus;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.model.UniqueKey;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.metadata.repository.InMemoryMetadataRepository;
import com.behsazan.schemaforge.metadata.repository.MetadataRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Guards the precise symptom: known Oracle drift must not vanish when DDL is blocked. */
class SchemaParityBlockingRegressionTest {
    @TempDir Path tempDir;

    @Test
    void oracleTemporalUniqueBlockStillReportsLiveDriftAndSafeCommentOnlySql() throws Exception {
        Table live = liveRoleAssignments();
        Table desired = desiredRoleAssignments();
        assertTrue(EaDialectExpressionGuard.tableBlockReason(DatabasePlatform.ORACLE, desired)
                .contains("ORACLE-KEY-TSTZ-001"));
        DatabaseSchema schema = DatabaseSchema.builder("IAM").addTable(desired).build();
        SchemaParityAssessment assessment = new SchemaParityAssessment(DatabasePlatform.ORACLE, 1);
        ArtifactGenerationContext context = context();

        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                schema, new InMemoryMetadataRepository(List.of(), List.of(live)), tempDir,
                DatabasePlatform.ORACLE, context, null, assessment);

        assertEquals("DRIFT_DETECTED", assessment.status());
        var item = assessment.tables().getFirst();
        assertEquals(SchemaParityAssessment.DriftStatus.DRIFT_DETECTED, item.driftStatus());
        assertEquals("BLOCKED", item.migrationStatus());
        assertTrue(item.migrationReason().contains("ORACLE-KEY-TSTZ-001"));
        assertTrue(item.differences().stream().anyMatch(change ->
                change.objectType().equals("COLUMN") && change.changeKind().equals("DROP_COLUMN")
                        && change.name().equals("USER_ACCOUNT_ID")));
        assertTrue(item.differences().stream().anyMatch(change ->
                change.objectType().equals("UNIQUE_KEY") && change.changeKind().equals("ADD")));
        assertFalse(Files.exists(tempDir.resolve("migration/oracle")),
                "blocked DDL must never create a Flyway migration file");
        assertTrue(context.ledger().snapshot().stream().anyMatch(descriptor ->
                descriptor.type() == ArtifactType.MIGRATION
                        && descriptor.status() == ArtifactStatus.BLOCKED));

        new SchemaParityReportWriter().write(tempDir, context, assessment);
        Path review = tempDir.resolve("reports/schema-parity/oracle/IAM.ROLE_ASSIGNMENTS.review.sql");
        assertTrue(Files.isRegularFile(review));
        String sql = Files.readString(review);
        assertTrue(sql.contains("DRIFT: COLUMN DROP_COLUMN USER_ACCOUNT_ID"));
        assertTrue(sql.contains("DRIFT: UNIQUE_KEY ADD"));
        assertTrue(sql.contains("ORACLE-KEY-TSTZ-001"));
        assertTrue(sql.lines().allMatch(line -> line.startsWith("--")),
                "review-only SQL must contain no executable statements");
        assertTrue(Files.readString(tempDir.resolve("reports/schema-parity/oracle.txt"))
                .contains("DRIFTED: 1"));
        Map<String, Object> manifest = assessment.manifestValue();
        assertEquals(false, manifest.get("zeroDriftInScope"));
        assertEquals("NOT_EVALUATED", manifest.get("wholeSchemaParity"));
        assertEquals(1L, manifest.get("blockedMigrations"));
    }

    @Test
    void summaryClassifiesExistingBlockedTableFromWorkbookEvidenceNotAsUnknown() throws Exception {
        DatabaseSchema schema = DatabaseSchema.builder("IAM")
                .addTable(desiredRoleAssignments()).build();
        ArtifactGenerationContext context = context();
        context.ledger().generated(context, ArtifactType.COMPARISON_WORKBOOK,
                DatabasePlatform.ORACLE, "IAM.ROLE_ASSIGNMENTS",
                "comparison/oracle/IAM.ROLE_ASSIGNMENTS.oracle.compare.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "SchemaCompareExcelWriter");
        context.ledger().blocked(context, ArtifactType.MIGRATION, DatabasePlatform.ORACLE,
                "IAM.ROLE_ASSIGNMENTS", "MigrationGenerationService",
                "MIGRATION_BLOCKED: ORACLE-KEY-TSTZ-001");
        SchemaParityAssessment parity = new SchemaParityAssessment(DatabasePlatform.ORACLE, 1);
        parity.recordPlan("IAM.ROLE_ASSIGNMENTS",
                new com.behsazan.schemaforge.migration.SchemaDiffEngine().diff(
                        DatabasePlatform.ORACLE, liveRoleAssignments(), desiredRoleAssignments()),
                "BLOCKED", "ORACLE-KEY-TSTZ-001");
        Path report = new GenerationSummaryReportWriter(new ArtifactNamingPolicy()).write(
                tempDir, context, List.of(schema), Set.of(DatabasePlatform.ORACLE),
                Map.of(), null, Map.of(DatabasePlatform.ORACLE, parity));
        String content = Files.readString(report);
        assertTrue(content.contains("Metadata Status      : AVAILABLE"));
        assertTrue(content.contains("Existing Tables      : 1"));
        assertTrue(content.contains("Unknown Tables       : 0"));
        assertTrue(content.contains("Parity Status        : DRIFT_DETECTED"));
        assertTrue(content.contains("Full Schema Parity   : NOT_EVALUATED"));
    }

    @Test
    void unavailableMetadataNeverBecomesFalseZeroDrift() throws Exception {
        Table desired = desiredRoleAssignments();
        SchemaParityAssessment parity = new SchemaParityAssessment(DatabasePlatform.ORACLE, 1);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(desired).build(),
                MetadataRepository.empty(), tempDir, DatabasePlatform.ORACLE, context(), null, parity);
        assertEquals("NOT_FULLY_EVALUATED", parity.status());
        assertEquals(1L, parity.count(SchemaParityAssessment.DriftStatus.NOT_EVALUATED));
        assertEquals(false, parity.manifestValue().get("zeroDriftInScope"));
    }

    @Test
    void matchingTableIsScopedMatchNotWholeSchemaCertification() throws Exception {
        Table table = liveRoleAssignments();
        SchemaParityAssessment parity = new SchemaParityAssessment(DatabasePlatform.ORACLE, 1);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(table).build(),
                new InMemoryMetadataRepository(List.of(), List.of(table)), tempDir,
                DatabasePlatform.ORACLE, context(), null, parity);
        assertEquals("NO_DETECTED_DIFF_IN_SCOPE", parity.status());
        assertEquals("NOT_EVALUATED", parity.manifestValue().get("wholeSchemaParity"));
    }

    private static Table liveRoleAssignments() {
        return Table.builder("IAM", "ROLE_ASSIGNMENTS")
                .addColumn(Column.required("ROLE_ASSIGNMENT_ID", DataType.numeric("NUMBER", 19, 0)))
                .addColumn(Column.required("VALID_FROM", DataType.simple("TIMESTAMP_WITH_TIME_ZONE")))
                .addColumn(Column.nullable("USER_ACCOUNT_ID", DataType.numeric("NUMBER", 19, 0)))
                .build();
    }

    private static Table desiredRoleAssignments() {
        return Table.builder("IAM", "ROLE_ASSIGNMENTS")
                .addColumn(Column.required("ROLE_ASSIGNMENT_ID", DataType.numeric("NUMBER", 19, 0)))
                .addColumn(Column.required("VALID_FROM", DataType.simple("TIMESTAMP_WITH_TIME_ZONE")))
                .addUniqueKey(new UniqueKey(Identifier.of("UK_ROLE_ASSIGNMENTS_TEMPORAL"),
                        List.of(Identifier.of("ROLE_ASSIGNMENT_ID"), Identifier.of("VALID_FROM"))))
                .build();
    }

    private static ArtifactGenerationContext context() {
        return ArtifactGenerationContext.create(ArtifactOrigin.ENTERPRISE_ARCHITECT,
                "IAM.xmi", "20261119_154700_000", OffsetDateTime.parse("2026-11-19T15:47:00+03:30"));
    }
}
