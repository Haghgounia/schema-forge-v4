package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.*;
import com.behsazan.schemaforge.artifact.manifest.ArtifactManifestWriter;
import com.behsazan.schemaforge.config.*;
import com.behsazan.schemaforge.metadata.repository.*;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.model.UniqueKey;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.validation.oracle.OracleDdlSanityChecker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Regression for the exact IAM/XMI family observed in ORA-02329. */
class EaOracleTemporalUniqueIamRegressionTest {
    @Test
    void blocksBothTemporalKeysButKeepsUnrelatedOracleDdlAndManifest() throws Exception {
        byte[] xml;
        try (var stream = getClass().getResourceAsStream("/iam-target-tagged-fk-xmi21.xml")) {
            assertNotNull(stream, "IAM EA fixture must be present");
            xml = stream.readAllBytes();
        }
        MetadataRepositoryResolver resolver = mock(MetadataRepositoryResolver.class);
        when(resolver.resolve(any(DatabasePlatform.class))).thenReturn(MetadataRepository.empty());
        ObjectMapper mapper = new ObjectMapper();
        var naming = new ArtifactNamingPolicy();
        var grant = GrantProperties.defaults();
        var spell = SpellCheckProperties.defaults();
        spell.setEnabled(false);
        var ea = EaImportProperties.defaults();
        ea.setDefaultSchema("IAM");
        var orchestrator = new EaGenerationOrchestrator(
                new SchemaPreparationService(AuditProperties.defaults(), grant, spell, mapper),
                resolver, ea, new ArtifactManifestWriter(mapper), naming,
                new ArtifactPackageBuilder(), new DiagramArtifactProducer(naming),
                new MigrationArtifactProducer(naming), new ComparisonArtifactProducer(naming),
                new CrudArtifactProducer(naming, resolver, grant), new OracleDdlSanityChecker());
        var file = new MockMultipartFile("file", "IAM-v1.1.xmi", "application/xml", xml);
        var baseline = orchestrator.prepare(file, "IAM-v1.1.xmi", "IAM", null, false);
        assertEquals(19, baseline.schema().tables().size());
        // The shared fixture is an earlier IAM revision: its ROLE_PERMISSIONS table
        // has no temporal UK, and ROLE_ASSIGNMENTS has only the ID+DOMAIN UK.
        // Do not turn the absence of a source constraint into a parser/guard bug.
        for (String tableName : List.of("ROLE_ASSIGNMENTS", "ROLE_PERMISSIONS")) {
            assertNull(EaDialectExpressionGuard.tableBlockReason(
                    DatabasePlatform.ORACLE, baseline.schema().findTable(tableName).orElseThrow()),
                    "Original IAM fixture must not invent an unsupported temporal key: " + tableName);
        }
        // Model the two *explicit* UKs in the newer IAM revision that produced
        // ORA-02329. Keep the shared XMI fixture untouched for all other tests.
        var prepared = withReportedTemporalKeys(baseline);
        for (String tableName : List.of("ROLE_ASSIGNMENTS", "ROLE_PERMISSIONS")) {
            var table = prepared.schema().findTable(tableName).orElseThrow();
            String reason = EaDialectExpressionGuard.tableBlockReason(DatabasePlatform.ORACLE, table);
            assertNotNull(reason, "Oracle TSTZ temporal UNIQUE should block " + tableName);
            assertTrue(reason.contains("ORACLE-KEY-TSTZ-001"), reason);
        }
        var context = ArtifactGenerationContext.create(
                ArtifactOrigin.ENTERPRISE_ARCHITECT, "IAM-v1.1.xmi", "20261118_170000_000",
                OffsetDateTime.parse("2026-11-18T17:00:00+03:30"));
        byte[] archive = orchestrator.generate(prepared, "IAM-v1.1", context, null,
                EnumSet.of(DatabasePlatform.ORACLE));
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (var zin = new ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (!entry.isDirectory()) entries.put(entry.getName(), zin.readAllBytes());
            }
        }
        assertTrue(entries.containsKey("manifest.json"));
        assertTrue(entries.keySet().stream().anyMatch(path ->
                path.startsWith("ddl/oracle/") && path.contains("IAM.PRINCIPALS")));
        assertFalse(entries.keySet().stream().anyMatch(path ->
                path.startsWith("ddl/oracle/") && path.contains("IAM.ROLE_ASSIGNMENTS")));
        assertFalse(entries.keySet().stream().anyMatch(path ->
                path.startsWith("ddl/oracle/") && path.contains("IAM.ROLE_PERMISSIONS")));
        assertFalse(entries.keySet().stream().anyMatch(path -> path.endsWith(".oracle.run-all.sql")));
        assertTrue(context.ledger().snapshot().stream().anyMatch(item ->
                item.type() == ArtifactType.DDL && item.platform() == DatabasePlatform.ORACLE
                        && item.logicalName().contains("ROLE_ASSIGNMENTS")
                        && item.status() == ArtifactStatus.BLOCKED
                        && item.outcomeReason().contains("ORACLE-KEY-TSTZ-001")));
        assertTrue(context.ledger().snapshot().stream().anyMatch(item ->
                item.type() == ArtifactType.DDL && item.platform() == DatabasePlatform.ORACLE
                        && item.logicalName().contains("ROLE_PERMISSIONS")
                        && item.status() == ArtifactStatus.BLOCKED));
        assertTrue(context.ledger().snapshot().stream().anyMatch(item ->
                item.type() == ArtifactType.RUN_SCRIPT && item.platform() == DatabasePlatform.ORACLE
                        && item.status() == ArtifactStatus.BLOCKED));
        var manifest = mapper.readTree(entries.get("manifest.json"));
        assertEquals("PARTIAL_SUCCESS", manifest.path("requestStatus").asText());
        assertTrue(manifest.path("artifactOutcomes").path("blocked").asInt() >= 3);
        assertEquals(0, manifest.path("artifactOutcomes").path("failed").asInt());
        assertTrue(entries.containsKey("reports/dialect-validation/oracle.txt"));
        String preflight = new String(entries.get("reports/dialect-validation/oracle.txt"),
                StandardCharsets.UTF_8);
        assertTrue(preflight.contains("STATUS: BLOCKED"));
        assertTrue(preflight.contains("ORACLE-KEY-TSTZ-001"));
        assertTrue(preflight.contains("ROLE_ASSIGNMENTS"));
        assertTrue(preflight.contains("ROLE_PERMISSIONS"));
        var gate = manifest.path("extensions").path("dialectValidation").path("oracle");
        assertEquals("BLOCKED", gate.path("status").asText());
        assertEquals("ORACLE_TEMPORAL_PK_UK_ONLY", gate.path("coverage").asText());
        assertEquals(19, gate.path("evaluatedTables").asInt());
        assertEquals(2, gate.path("errorCount").asInt());
        assertEquals(2, gate.path("blockedTableCount").asInt());
        assertEquals(false, gate.path("allOracleRulesEvaluated").asBoolean());
        assertTrue(entries.keySet().stream().noneMatch(path ->
                path.startsWith("migration/oracle/") &&
                        (path.contains("ROLE_ASSIGNMENTS") || path.contains("ROLE_PERMISSIONS"))));
    }

    private static PreparedSchema withReportedTemporalKeys(PreparedSchema baseline) {
        DatabaseSchema source = baseline.schema();
        var builder = DatabaseSchema.builder(source.name().value())
                .description(source.description().value());
        source.metadata().forEach(builder::metadata);
        source.sequences().forEach(builder::addSequence);
        for (Table table : source.tables()) {
            String name = table.qualifiedName().name().value();
            if (name.equals("ROLE_ASSIGNMENTS")) {
                builder.addTable(withUniqueKey(table,
                        "UK_ROLE_ASSIGNMENTS_SECURITY_DOMAIN_ID_PRINCIPAL_ID_ACCESS_ROLE_ID_ACCESS_SCOPE_ID_VALID_FROM",
                        List.of("SECURITY_DOMAIN_ID", "PRINCIPAL_ID", "ACCESS_ROLE_ID",
                                "ACCESS_SCOPE_ID", "VALID_FROM")));
            } else if (name.equals("ROLE_PERMISSIONS")) {
                builder.addTable(withUniqueKey(table,
                        "UK_ROLE_PERMISSIONS_ACCESS_ROLE_ID_ACCESS_PERMISSION_ID_VALID_FROM",
                        List.of("ACCESS_ROLE_ID", "ACCESS_PERMISSION_ID", "VALID_FROM")));
            } else {
                builder.addTable(table);
            }
        }
        // The two extra keys add no columns and do not alter the canonical
        // validation issues established by the original EA preparation pass.
        return new PreparedSchema(builder.build(), baseline.validationReport());
    }

    private static Table withUniqueKey(Table source, String keyName, List<String> columns) {
        var builder = Table.builder(
                source.qualifiedName().schemaName().orElseThrow().value(),
                source.qualifiedName().name().value())
                .persianName(source.persianName().value())
                .description(source.description().value());
        source.columns().forEach(builder::addColumn);
        source.primaryKey().ifPresent(builder::primaryKey);
        source.foreignKeys().forEach(builder::addForeignKey);
        source.uniqueKeys().forEach(builder::addUniqueKey);
        source.checkConstraints().forEach(builder::addCheck);
        source.indexes().forEach(builder::addIndex);
        source.physicalOptions().forEach(builder::physicalOption);
        builder.addUniqueKey(new UniqueKey(Identifier.of(keyName),
                columns.stream().map(Identifier::of).toList()));
        return builder.build();
    }
}
