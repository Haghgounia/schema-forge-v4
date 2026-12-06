package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactNamingPolicy;
import com.behsazan.schemaforge.artifact.ArtifactOrigin;
import com.behsazan.schemaforge.artifact.ArtifactStatus;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.artifact.manifest.ArtifactManifestWriter;
import com.behsazan.schemaforge.config.AuditProperties;
import com.behsazan.schemaforge.config.EaImportProperties;
import com.behsazan.schemaforge.config.GrantProperties;
import com.behsazan.schemaforge.config.SpellCheckProperties;
import com.behsazan.schemaforge.metadata.repository.MetadataRepository;
import com.behsazan.schemaforge.metadata.repository.MetadataRepositoryResolver;
import com.behsazan.schemaforge.validation.oracle.OracleDdlSanityChecker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Exact EA XMI 2.1 named-FK + Oracle 3-arg-regex family, selected against all DBMS. */
class EaMultiplatformIamFailClosedRegressionTest {
    @Test
    void emitsOracleArtifactsAndBlocksUnprovenDialectSqlWithManifestEvidence() throws Exception {
        String input;
        try (var stream = getClass().getResourceAsStream("/iam-target-tagged-fk-xmi21.xml")) {
            assertNotNull(stream);
            input = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(input.contains("name=\"FK_IDENTITY_LI_PRINCIPALS\""));
        assertTrue(input.contains("PRINCIPAL_UUID must satisfy canonical lower-case UUID format"));
        input = input.replace("name=\"FK_IDENTITY_LI_PRINCIPALS\"",
                "name=\"FK_IDENTITY_LINKS_PRINCIPAL_1\"")
                .replace("PRINCIPAL_UUID must satisfy canonical lower-case UUID format (application and DB validation)",
                        "REGEXP_LIKE(PRINCIPAL_UUID, '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$', 'c')");
        var file = new MockMultipartFile("file", "IAM-v1.1.xmi", "application/xml",
                input.getBytes(StandardCharsets.UTF_8));
        ObjectMapper mapper = new ObjectMapper();
        MetadataRepositoryResolver resolver = mock(MetadataRepositoryResolver.class);
        when(resolver.resolve(any(DatabasePlatform.class))).thenReturn(MetadataRepository.empty());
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
        var prepared = orchestrator.prepare(file, "IAM-v1.1.xmi", "IAM", null, false);
        assertEquals(19, prepared.schema().tables().size());
        var context = ArtifactGenerationContext.create(
                ArtifactOrigin.ENTERPRISE_ARCHITECT, "IAM-v1.1.xmi", "20261118_150000_000",
                OffsetDateTime.parse("2026-11-18T15:00:00+03:30"));
        byte[] output = orchestrator.generate(prepared, "IAM-v1.1", context, null,
                EnumSet.allOf(DatabasePlatform.class));
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (var unzip = new ZipInputStream(new java.io.ByteArrayInputStream(output))) {
            java.util.zip.ZipEntry entry;
            while ((entry = unzip.getNextEntry()) != null) {
                if (!entry.isDirectory()) files.put(entry.getName(), unzip.readAllBytes());
            }
        }
        assertTrue(files.containsKey("manifest.json"));
        assertTrue(files.keySet().stream().anyMatch(path ->
                path.startsWith("ddl/oracle/") && path.contains("IAM.PRINCIPALS")));
        assertFalse(files.keySet().stream().anyMatch(path ->
                (path.startsWith("ddl/postgresql/") || path.startsWith("ddl/sqlserver/"))
                        && path.toUpperCase().contains("PRINCIPALS")));
        assertTrue(context.ledger().snapshot().stream().anyMatch(item ->
                item.type() == ArtifactType.DDL
                        && item.platform() == DatabasePlatform.POSTGRESQL
                        && item.status() == ArtifactStatus.BLOCKED
                        && item.logicalName().contains("PRINCIPALS")
                        && item.outcomeReason().contains("EA_CHECK_DIALECT_UNSUPPORTED")));
        assertTrue(context.ledger().snapshot().stream().anyMatch(item ->
                item.type() == ArtifactType.DDL
                        && item.platform() == DatabasePlatform.SQLSERVER
                        && item.status() == ArtifactStatus.BLOCKED
                        && item.logicalName().contains("PRINCIPALS")));
        assertTrue(context.ledger().snapshot().stream().anyMatch(item ->
                item.type() == ArtifactType.RUN_SCRIPT
                        && item.platform() == DatabasePlatform.ORACLE
                        && item.status() == ArtifactStatus.GENERATED));
        var manifest = mapper.readTree(files.get("manifest.json"));
        assertEquals("PARTIAL_SUCCESS", manifest.path("requestStatus").asText());
        assertEquals(0, manifest.path("artifactOutcomes").path("failed").asInt());
        assertEquals(1, manifest.path("extensions").path("ddlConstraintCoverage")
                .path("postgresql").path("unsupportedDialectExpression").asInt());
        assertEquals(1, manifest.path("extensions").path("ddlConstraintCoverage")
                .path("sqlserver").path("unsupportedDialectExpression").asInt());
        assertEquals(0, manifest.path("extensions").path("ddlConstraintCoverage")
                .path("oracle").path("unsupportedDialectExpression").asInt());
    }
}
