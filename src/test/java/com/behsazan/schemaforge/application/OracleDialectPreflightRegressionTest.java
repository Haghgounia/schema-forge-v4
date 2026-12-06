package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactOrigin;
import com.behsazan.schemaforge.artifact.ArtifactStatus;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.dialect.oracle.OracleTemporalKeyGuard;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.PrimaryKey;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.model.UniqueKey;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OracleDialectPreflightRegressionTest {
    @TempDir Path tempDir;

    @Test
    void preflightReportsBothIamBlockedTablesBeforeRendering() {
        DatabaseSchema schema = DatabaseSchema.builder("IAM")
                .addTable(withTemporalUnique("ROLE_ASSIGNMENTS", "UK_ROLE_ASSIGNMENTS_TIME", "TIMESTAMP_WITH_TIME_ZONE"))
                .addTable(withTemporalUnique("ROLE_PERMISSIONS", "UK_ROLE_PERMISSIONS_TIME", "TIMESTAMP_WITH_TIME_ZONE"))
                .addTable(withTemporalUnique("ACCESS_ROLES", "UK_ACCESS_ROLES_TIME", "TIMESTAMP"))
                .build();
        OracleDialectPreflight.Result result = OracleDialectPreflight.validate(schema);
        assertEquals("BLOCKED", result.status());
        assertEquals(3, result.evaluatedTables());
        assertEquals(2, result.errorCount());
        assertEquals(2L, result.blockedTableCount());
        assertEquals("ROLE_ASSIGNMENTS", result.issues().get(0).table().split("\\.")[1]);
        assertTrue(result.issues().get(0).reason().contains("ORACLE-KEY-TSTZ-001"));
        assertEquals("UK_ROLE_PERMISSIONS_TIME", result.issues().get(1).constraint());
        assertEquals("ERROR", result.issues().get(1).severity());
        assertTrue(result.firstBlockReason(schema.tables().getFirst()).contains("ORA-02329"));
        assertEquals(null, result.firstBlockReason(schema.tables().getLast()));
    }

    @Test
    void multipleViolationsInOneTableAreNotSilentlyLost() {
        Table table = Table.builder("IAM", "ROLE_ASSIGNMENTS")
                .addColumn(Column.required("ID", DataType.simple("NUMBER")))
                .addColumn(Column.required("VALID_FROM", DataType.simple("TIMESTAMP_WITH_TIME_ZONE")))
                .addUniqueKey(new UniqueKey(Identifier.of("UK_FIRST"), List.of(Identifier.of("VALID_FROM"))))
                .addUniqueKey(new UniqueKey(Identifier.of("UK_SECOND"), List.of(Identifier.of("VALID_FROM"))))
                .build();
        OracleDialectPreflight.Result result = OracleDialectPreflight.validate(
                DatabaseSchema.builder("IAM").addTable(table).build());
        assertEquals(2, result.errorCount());
        assertEquals(1L, result.blockedTableCount());
        assertEquals("UK_FIRST", result.issues().getFirst().constraint());
        assertEquals("UK_SECOND", result.issues().getLast().constraint());
        assertEquals(OracleTemporalKeyGuard.tableBlockReason(table), result.firstBlockReason(table));
    }

    @Test
    void localTimeZoneAndOrdinaryTimestampAreNotMisreported() {
        DatabaseSchema schema = DatabaseSchema.builder("IAM")
                .addTable(withTemporalUnique("ROLE_ASSIGNMENTS", "UK_ONE", "TIMESTAMP_WITH_LOCAL_TIME_ZONE"))
                .addTable(withTemporalUnique("ROLE_PERMISSIONS", "UK_TWO", "TIMESTAMP"))
                .build();
        OracleDialectPreflight.Result result = OracleDialectPreflight.validate(schema);
        assertEquals("NO_DETECTED_BLOCKER_IN_SCOPE", result.status());
        assertEquals(0, result.errorCount());
        assertEquals(0L, result.blockedTableCount());
        assertEquals(false, result.manifestValue().get("allOracleRulesEvaluated"));
    }

    @Test
    void manifestAndTextReportExposeIndependentModelOnlyEvidence() throws Exception {
        Table table = withTemporalUnique("ROLE_ASSIGNMENTS", "UK_TIME", "TIMESTAMP_WITH_TIME_ZONE");
        OracleDialectPreflight.Result result = OracleDialectPreflight.validate(
                DatabaseSchema.builder("IAM").addTable(table).build());
        Map<String, Object> manifest = result.manifestValue();
        assertEquals(OracleDialectPreflight.CONTRACT, manifest.get("contract"));
        assertEquals(OracleDialectPreflight.COVERAGE, manifest.get("coverage"));
        assertEquals("BLOCKED", manifest.get("status"));
        assertEquals(1, manifest.get("errorCount"));
        assertEquals(1L, manifest.get("blockedTableCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, String>> issues = (List<Map<String, String>>) manifest.get("issues");
        assertEquals("UK_TIME", issues.getFirst().get("constraint"));
        assertEquals("VALID_FROM", issues.getFirst().get("column"));

        ArtifactGenerationContext context = ArtifactGenerationContext.create(
                ArtifactOrigin.ENTERPRISE_ARCHITECT, "IAM.xmi", "20261119_174500_000",
                OffsetDateTime.parse("2026-11-19T17:45:00+03:30"));
        Path report = new OracleDialectPreflightReportWriter().write(tempDir, context, result);
        assertEquals(tempDir.resolve("reports/dialect-validation/oracle.txt"), report);
        String body = Files.readString(report);
        assertTrue(body.contains("STATUS: BLOCKED"));
        assertTrue(body.contains("CONSTRAINT: UK_TIME"));
        assertTrue(body.contains("COVERAGE: ORACLE_TEMPORAL_PK_UK_ONLY"));
        assertFalse(body.contains("ALTER TABLE"));
        assertFalse(body.contains("CREATE TABLE"));
        assertTrue(context.ledger().snapshot().stream().anyMatch(item ->
                item.type() == ArtifactType.ISSUE_REPORT && item.status() == ArtifactStatus.GENERATED));
    }

    private static Table withTemporalUnique(String tableName, String uniqueName, String type) {
        return Table.builder("IAM", tableName)
                .addColumn(Column.required("ID", DataType.simple("NUMBER")))
                .addColumn(Column.required("VALID_FROM", DataType.simple(type)))
                .primaryKey(new PrimaryKey(Identifier.of("PK_" + tableName), List.of(Identifier.of("ID"))))
                .addUniqueKey(new UniqueKey(Identifier.of(uniqueName),
                        List.of(Identifier.of("ID"), Identifier.of("VALID_FROM"))))
                .build();
    }
}
