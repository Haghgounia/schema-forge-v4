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

import static org.junit.jupiter.api.Assertions.*;

/** Same live->desired TableMigrationPlan must drive all four linked artifacts. */
class UnifiedMigrationControlsRegressionTest {
    @TempDir Path output;

    @Test
    void oracleUtcApprovalGateBlocksFlywayButEmitsThreeReviewControls() throws Exception {
        Table live = live();
        Table desired = desiredWithUtc();
        MigrationControlAssessment controls = new MigrationControlAssessment(DatabasePlatform.ORACLE);
        SchemaParityAssessment parity = new SchemaParityAssessment(DatabasePlatform.ORACLE, 1);
        ArtifactGenerationContext ctx = context();
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(desired).build(),
                new InMemoryMetadataRepository(List.of(), List.of(live)), output,
                DatabasePlatform.ORACLE, ctx, null, parity, controls);

        assertEquals(1, controls.entries().size());
        var entry = controls.entries().getFirst();
        assertEquals("BLOCKED", entry.migrationStatus());
        assertTrue(entry.migrationReason().contains("MIGRATION_APPROVAL_REQUIRED"));
        assertEquals("IAM.ROLE_PERMISSIONS", entry.table());
        assertEquals(64, entry.planFingerprint().length());
        assertTrue(entry.approvalRequired());
        assertTrue(entry.reviewChanges() >= 2);
        assertTrue(entry.destructiveChanges() >= 1);
        assertEquals("", entry.migrationPath());
        assertFalse(Files.exists(output.resolve("migration/oracle")));
        assertTrue(entry.precheckPath().startsWith("reports/migration-controls/oracle/"));
        assertTrue(entry.reviewPath().startsWith("reports/migration-controls/oracle/"));
        assertTrue(entry.postcheckPath().startsWith("reports/migration-controls/oracle/"));
        String precheck = Files.readString(output.resolve(entry.precheckPath()));
        String review = Files.readString(output.resolve(entry.reviewPath()));
        String postcheck = Files.readString(output.resolve(entry.postcheckPath()));
        assertTrue(postcheck.contains("DEFERRED_NOT_EXECUTED"));
        assertTrue(postcheck.contains("APPLIED_CHANGE_POSTCHECK"));
        assertFalse(postcheck.contains("EXPECTED_COUNT=0"),
                "Unreleased DROP must not be reported as an applied change");
        assertTrue(precheck.contains("SYS_EXTRACT_UTC(VALID_FROM)"));
        assertTrue(precheck.contains("DUPLICATE_GROUPS"));
        assertTrue(precheck.contains("FROM ALL_CONSTRAINTS"));
        assertTrue(postcheck.contains("FROM ALL_TAB_COLS"));
        assertTrue(postcheck.contains("POSTCHECK DOES NOT CERTIFY ZERO DRIFT"));
        assertTrue(review.lines().allMatch(line -> line.isBlank() || line.startsWith("--")));
        assertTrue(review.contains("-- DRIFT: COLUMN ADD_COLUMN VALID_FROM_UTC"));
        assertTrue(review.contains("-- PROPOSED MIGRATION SNAPSHOT"));
        assertTrue(review.contains("-- | ALTER TABLE IAM.ROLE_PERMISSIONS ADD VALID_FROM_UTC"));
        assertTrue(review.contains("-- | ALTER TABLE IAM.ROLE_PERMISSIONS ADD CONSTRAINT"));
        assertTrue(precheck.contains("DUPLICATE_GROUPS"),
                "Approval hold must preserve read-only unique-candidate check");
        MigrationControlArtifactWriter.assertOnlySelectStatements(precheck);
        MigrationControlArtifactWriter.assertOnlySelectStatements(postcheck);
        assertEquals(3, ctx.ledger().snapshot().stream().filter(item ->
                item.type() == ArtifactType.ISSUE_REPORT && item.status() == ArtifactStatus.GENERATED).count());
        Map<String, Object> manifest = controls.manifestValue();
        assertEquals("schemaforge-unified-migration-controls/v2", manifest.get("contract"));
        assertEquals("BLOCK_ENTIRE_PLAN_WHEN_REVIEW_OR_DESTRUCTIVE", manifest.get("approvalPolicy"));
        assertEquals(false, manifest.get("executionAuthorized"));
        assertEquals(1L, manifest.get("approvalRequiredPlans"));
        assertEquals(1, manifest.get("planCount"));
        assertEquals("DRIFT_DETECTED", parity.status());
    }

    @Test
    void blockedOracleTemporalUniqueStillReceivesCommentOnlyReviewWithoutFlyway() throws Exception {
        Table desired = Table.builder("IAM", "ROLE_PERMISSIONS")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 19, 0)))
                .addColumn(Column.required("VALID_FROM", DataType.simple("TIMESTAMP_WITH_TIME_ZONE")))
                .addUniqueKey(new UniqueKey(Identifier.of("UK_INVALID_TEMPORAL"),
                        List.of(Identifier.of("ID"), Identifier.of("VALID_FROM"))))
                .build();
        MigrationControlAssessment controls = new MigrationControlAssessment(DatabasePlatform.ORACLE);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(desired).build(),
                new InMemoryMetadataRepository(List.of(), List.of(live())), output,
                DatabasePlatform.ORACLE, context(), null,
                new SchemaParityAssessment(DatabasePlatform.ORACLE, 1), controls);
        assertEquals(1, controls.entries().size());
        var entry = controls.entries().getFirst();
        assertEquals("BLOCKED", entry.migrationStatus());
        assertEquals("", entry.migrationPath());
        assertTrue(entry.migrationReason().contains("ORACLE-KEY-TSTZ-001"));
        assertFalse(Files.exists(output.resolve("migration/oracle")));
        assertTrue(Files.readString(output.resolve(entry.reviewPath())).contains("ORACLE-KEY-TSTZ-001"));
        assertTrue(Files.readString(output.resolve(entry.reviewPath())).lines()
                .allMatch(line -> line.isBlank() || line.startsWith("--")));
        assertFalse(Files.readString(output.resolve(entry.precheckPath())).contains("DUPLICATE_GROUPS"));
    }

    @Test
    void matchingOracleTableDoesNotProduceStaleCompanionFiles() throws Exception {
        Table same = live();
        MigrationControlAssessment controls = new MigrationControlAssessment(DatabasePlatform.ORACLE);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(same).build(),
                new InMemoryMetadataRepository(List.of(), List.of(same)), output,
                DatabasePlatform.ORACLE, context(), null,
                new SchemaParityAssessment(DatabasePlatform.ORACLE, 1), controls);
        assertEquals(0, controls.entries().size());
        assertFalse(Files.exists(output.resolve("reports/migration-controls")));
        assertFalse(Files.exists(output.resolve("migration/oracle")));
    }

    @Test
    void unavailableMetadataDoesNotPretendToHavePreparedAnyControls() throws Exception {
        MigrationControlAssessment controls = new MigrationControlAssessment(DatabasePlatform.ORACLE);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(desiredWithUtc()).build(),
                MetadataRepository.empty(), output, DatabasePlatform.ORACLE,
                context(), null, new SchemaParityAssessment(DatabasePlatform.ORACLE, 1), controls);
        assertTrue(controls.entries().isEmpty());
        assertFalse(Files.exists(output.resolve("reports/migration-controls")));
    }

    @Test
    void readOnlyValidationRejectsDdlInjectionInFutureTemplates() {
        assertThrows(IllegalStateException.class, () ->
                MigrationControlArtifactWriter.assertOnlySelectStatements(
                        "SELECT COUNT(*) FROM IAM.ROLE_PERMISSIONS;\nALTER TABLE IAM.ROLE_PERMISSIONS DROP COLUMN ID;"));
    }

    @Test
    void unsupportedDialectProducesNoOracleOnlyCompanions() throws Exception {
        MigrationControlAssessment controls = new MigrationControlAssessment(DatabasePlatform.POSTGRESQL);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(desiredWithUtc()).build(),
                new InMemoryMetadataRepository(List.of(), List.of(live())), output,
                DatabasePlatform.POSTGRESQL, context(), null,
                new SchemaParityAssessment(DatabasePlatform.POSTGRESQL, 1), controls);
        assertTrue(controls.entries().isEmpty());
        assertEquals("NOT_IMPLEMENTED", controls.manifestValue().get("coverage"));
        assertFalse(Files.exists(output.resolve("reports/migration-controls")));
    }


    @Test
    void safeOnlyOracleChangeStillEmitsMigrationAndAppliedPostcheck() throws Exception {
        Table live = Table.builder("IAM", "SAFE_TABLE")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 19, 0))).build();
        Table desired = Table.builder("IAM", "SAFE_TABLE")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 19, 0)))
                .addColumn(Column.nullable("NICKNAME", DataType.varchar("VARCHAR2", 20))).build();
        var controls = new MigrationControlAssessment(DatabasePlatform.ORACLE);
        var parity = new SchemaParityAssessment(DatabasePlatform.ORACLE, 1);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(desired).build(),
                new InMemoryMetadataRepository(List.of(), List.of(live)), output,
                DatabasePlatform.ORACLE, context(), null, parity, controls);
        assertEquals(1, controls.entries().size());
        var entry = controls.entries().getFirst();
        assertEquals("GENERATED", entry.migrationStatus());
        assertFalse(entry.approvalRequired());
        assertTrue(Files.isRegularFile(output.resolve(entry.migrationPath())));
        assertTrue(Files.readString(output.resolve(entry.migrationPath())).contains("ADD NICKNAME"));
        String postcheck = Files.readString(output.resolve(entry.postcheckPath()));
        assertTrue(postcheck.contains("'MATCH' ELSE 'MISMATCH'"));
        assertFalse(postcheck.contains("'DEFERRED_NOT_EXECUTED'"));
        MigrationControlArtifactWriter.assertOnlySelectStatements(postcheck);
    }

    @Test
    void oracleGeneratedExpressionNeverEscapesToOtherDialects() throws Exception {
        Table desired = desiredWithUtc();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            String reason = EaDialectExpressionGuard.tableBlockReason(platform, desired);
            if (platform == DatabasePlatform.ORACLE) {
                assertEquals(null, reason);
            } else {
                assertTrue(reason != null && reason.contains("EA_GENERATED_EXPRESSION_DIALECT_UNSUPPORTED"),
                        platform.name() + ": expected a fail-closed generated expression blocker");
            }
        }
        Table portable = Table.builder("IAM", "PORTABLE_TABLE")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 19, 0)))
                .addColumn(new Column(Identifier.of("ID_PLUS_ONE"), DataType.numeric("NUMBER", 19, 0),
                        true, null, null, false, 2, "ID + 1"))
                .build();
        assertEquals(null, EaDialectExpressionGuard.tableBlockReason(DatabasePlatform.POSTGRESQL, portable));
    }

    @Test
    void crossDialectBlockedMigrationKeepsParityWithoutGeneratedSql() throws Exception {
        Table desired = desiredWithUtc();
        var parity = new SchemaParityAssessment(DatabasePlatform.POSTGRESQL, 1);
        var controls = new MigrationControlAssessment(DatabasePlatform.POSTGRESQL);
        new MigrationArtifactProducer(new ArtifactNamingPolicy()).writeMigrationArtifacts(
                DatabaseSchema.builder("IAM").addTable(desired).build(),
                new InMemoryMetadataRepository(List.of(), List.of(live())), output,
                DatabasePlatform.POSTGRESQL, context(), null, parity, controls);
        assertEquals("DRIFT_DETECTED", parity.status());
        assertEquals(0, controls.entries().size());
        assertFalse(Files.exists(output.resolve("migration/postgresql")));
    }

    private static Table live() {
        return Table.builder("IAM", "ROLE_PERMISSIONS")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 19, 0)))
                .addColumn(Column.required("VALID_FROM", DataType.simple("TIMESTAMP_WITH_TIME_ZONE")))
                .addColumn(Column.nullable("RECORD_VERSION", DataType.numeric("NUMBER", 19, 0)))
                .build();
    }

    private static Table desiredWithUtc() {
        return Table.builder("IAM", "ROLE_PERMISSIONS")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 19, 0)))
                .addColumn(Column.required("VALID_FROM", DataType.simple("TIMESTAMP_WITH_TIME_ZONE")))
                .addColumn(new Column(Identifier.of("VALID_FROM_UTC"),
                        DataType.simple("TIMESTAMP"), true, null, null, false, 3,
                        "SYS_EXTRACT_UTC(VALID_FROM)"))
                .addUniqueKey(new UniqueKey(Identifier.of("UK_ROLE_PERMISSIONS_UTC"),
                        List.of(Identifier.of("ID"), Identifier.of("VALID_FROM_UTC"))))
                .build();
    }

    private static ArtifactGenerationContext context() {
        return ArtifactGenerationContext.create(ArtifactOrigin.ENTERPRISE_ARCHITECT,
                "IAM.xmi", "20261121_102200_000",
                OffsetDateTime.parse("2026-11-21T10:22:00+03:30"));
    }
}
