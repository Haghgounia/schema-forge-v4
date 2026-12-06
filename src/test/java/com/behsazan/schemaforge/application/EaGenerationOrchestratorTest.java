package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.TestSamplePaths;
import com.behsazan.schemaforge.artifact.ArtifactDescriptor;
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
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.PrimaryKey;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.Description;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.metadata.repository.MetadataRepository;
import com.behsazan.schemaforge.metadata.repository.MetadataRepositoryResolver;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import com.behsazan.schemaforge.validation.oracle.OracleDdlSanityChecker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Focused regression tests for the C8.9 Enterprise Architect orchestration boundary. */
class EaGenerationOrchestratorTest {
    private static final String TIMESTAMP = "20260823_053000_000";

    @Test
    void generatesPerTableDdlDependencyOrderedRunAllAndEaManifest() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        MetadataRepositoryResolver resolver = emptyResolver();
        EaGenerationOrchestrator orchestrator = orchestrator(objectMapper, resolver, "FEE");
        MockMultipartFile file = sampleFile();

        PreparedSchema prepared = orchestrator.prepare(file, "ea-sample.xml", null);
        ArtifactGenerationContext context = context("ea-sample.xml");
        Map<String, byte[]> entries = unzip(orchestrator.generate(prepared, "ea-sample", context));

        String oracleFeeVersion = "ddl/oracle/FEE.FEE_VERSION_" + TIMESTAMP + ".oracle.sql";
        String oracleRegulatory = "ddl/oracle/FEE.REGULATORY_RULE_" + TIMESTAMP + ".oracle.sql";
        String postgresFeeVersion = "ddl/postgresql/fee.fee_version_" + TIMESTAMP + ".postgresql.sql";
        assertTrue(entries.containsKey(oracleFeeVersion));
        assertTrue(entries.containsKey(oracleRegulatory));
        assertTrue(entries.containsKey(postgresFeeVersion));

        String runAllName = "scripts/oracle/ea-sample_" + TIMESTAMP + ".oracle.run-all.sql";
        String runAll = new String(entries.get(runAllName), StandardCharsets.UTF_8);
        assertTrue(runAll.startsWith("WHENEVER OSERROR EXIT FAILURE ROLLBACK" + System.lineSeparator()),
                "Oracle integrated deployment must fail fast even on OS errors");
        assertTrue(runAll.contains("WHENEVER SQLERROR EXIT SQL.SQLCODE ROLLBACK"),
                "Oracle integrated deployment must stop on first failing SQL statement");
        assertTrue(runAll.indexOf("WHENEVER SQLERROR EXIT") < runAll.indexOf("CREATE TABLE"),
                "Oracle error guard must precede all schema objects");
        assertEquals(1, runAll.split("WHENEVER SQLERROR EXIT", -1).length - 1);
        assertTrue(runAll.indexOf("FEE.FEE_VERSION_" + TIMESTAMP + ".oracle.sql")
                < runAll.indexOf("FEE.REGULATORY_RULE_" + TIMESTAMP + ".oracle.sql"));
        assertTrue(runAll.contains("PHASE 1 - TABLES"));
        assertTrue(runAll.contains("PHASE 3 - FOREIGN KEYS"));
        assertTrue(runAll.lastIndexOf("CREATE TABLE") < runAll.indexOf("FOREIGN KEY"));

        long runAllCount = entries.entrySet().stream()
                .filter(entry -> entry.getKey().endsWith(".run-all.sql"))
                .peek(entry -> {
                    String sql = new String(entry.getValue(), StandardCharsets.UTF_8);
                    assertTrue(sql.contains("CREATE TABLE"), entry.getKey());
                    if (!entry.getKey().contains("/oracle/")) {
                        assertFalse(sql.contains("WHENEVER SQLERROR EXIT"), entry.getKey());
                        assertFalse(sql.contains("WHENEVER OSERROR EXIT"), entry.getKey());
                    }
                    assertTrue(sql.contains("PHASE 3 - FOREIGN KEYS"), entry.getKey());
                    assertTrue(sql.lastIndexOf("CREATE TABLE") < sql.indexOf("FOREIGN KEY"), entry.getKey());
                })
                .count();
        assertEquals(DatabasePlatform.values().length, runAllCount);

        String summary = new String(
                entries.get("reports/schemaforge-generation-summary.txt"), StandardCharsets.UTF_8);
        assertTrue(summary.contains("Request Type         : ENTERPRISE_ARCHITECT"));
        assertTrue(summary.contains("Extracted Tables     : 2"));
        assertTrue(summary.contains("Metadata Status      : UNAVAILABLE"));
        assertTrue(summary.contains("FEE.FEE_VERSION"));
        assertTrue(summary.contains("FEE.REGULATORY_RULE"));

        JsonNode manifest = objectMapper.readTree(entries.get("manifest.json"));
        assertEquals("schemaforge-manifest/v1", manifest.path("manifestContract").asText());
        assertEquals(2, manifest.path("extensions").path("enterpriseArchitect")
                .path("dependencyOrder").size());
    }


    @Test
    void blocksSqlServerPerTableDdlWhenForeignKeyTypesAreIncompatible() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        EaGenerationOrchestrator orchestrator = orchestrator(objectMapper, emptyResolver(), "FEE");
        PreparedSchema prepared = orchestrator.prepare(
                sqlServerForeignKeyMismatchFile(), "ea-sqlserver-fk-mismatch.xml", null);
        ArtifactGenerationContext context = context("ea-sqlserver-fk-mismatch.xml");

        Map<String, byte[]> entries = unzip(orchestrator.generate(
                prepared, "ea-sqlserver-fk-mismatch", context, null,
                java.util.Set.of(DatabasePlatform.SQLSERVER)));

        assertTrue(entries.containsKey(
                "ddl/sqlserver/FEE.FEE_VERSION_" + TIMESTAMP + ".sqlserver.sql"));
        assertFalse(entries.containsKey(
                "ddl/sqlserver/FEE.REGULATORY_RULE_" + TIMESTAMP + ".sqlserver.sql"));
        assertFalse(entries.keySet().stream().anyMatch(name -> name.endsWith(".run-all.sql")));

        ArtifactDescriptor blockedDdl = context.ledger().snapshot().stream()
                .filter(descriptor -> descriptor.type() == ArtifactType.DDL)
                .filter(descriptor -> descriptor.platform() == DatabasePlatform.SQLSERVER)
                .filter(descriptor -> descriptor.status() == ArtifactStatus.BLOCKED)
                .findFirst()
                .orElseThrow();
        assertTrue(blockedDdl.logicalName().contains("FEE.REGULATORY_RULE"));
        assertTrue(blockedDdl.outcomeReason().contains("PER_TABLE_DDL_BLOCKED"));
        assertTrue(blockedDdl.outcomeReason().contains("SQLSERVER_FK_TYPE_MISMATCH"));
        assertTrue(blockedDdl.outcomeReason().contains("DECIMAL(6,0)"));
        assertTrue(blockedDdl.outcomeReason().contains("DECIMAL(5,0)"));

        JsonNode manifest = objectMapper.readTree(entries.get("manifest.json"));
        assertEquals("PARTIAL_SUCCESS", manifest.path("requestStatus").asText());
        assertEquals(3, manifest.path("artifactOutcomes").path("blocked").asInt(),
                "per-table DDL, integrated run-all, and dependent migration must be blocked");
        assertTrue(context.ledger().snapshot().stream().anyMatch(descriptor ->
                descriptor.type() == ArtifactType.MIGRATION
                        && descriptor.platform() == DatabasePlatform.SQLSERVER
                        && descriptor.status() == ArtifactStatus.BLOCKED
                        && descriptor.outcomeReason().contains("SQLSERVER_FK_TYPE_MISMATCH")));
        assertFalse(entries.keySet().stream().anyMatch(name -> name.startsWith("migration/sqlserver/")));
    }

    @Test
    void blocksMySqlMultipleAutoIncrementTableWithoutAbortingEaGeneration() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        EaGenerationOrchestrator orchestrator = orchestrator(objectMapper, emptyResolver(), "DPS2");
        ArtifactGenerationContext context = context("ea-mysql-multiple-auto-increment.xml");

        Column registryId = new Column(
                Identifier.of("EXT_REGISTRY_ID"),
                DataType.numeric("NUMBER", 19, 0),
                false, null, Description.empty(), true, 1);
        Column statusCode = new Column(
                Identifier.of("REGISTRATION_STATUS_CODE"),
                DataType.varchar("VARCHAR2", 20),
                false, null, Description.empty(), true, 2);
        Table table = Table.builder("DPS2", "DEPOSIT_ACCOUNT_EXT_REGISTRY")
                .addColumn(registryId)
                .addColumn(statusCode)
                .primaryKey(new PrimaryKey(
                        Identifier.of("PK_DEP_ACC_EXT_REG"),
                        List.of(Identifier.of("EXT_REGISTRY_ID"))))
                .build();
        PreparedSchema prepared = new PreparedSchema(
                DatabaseSchema.builder("DPS2").addTable(table).build(),
                new ValidationReport(true, List.of()));

        Map<String, byte[]> entries = unzip(orchestrator.generate(
                prepared,
                "ea-mysql-multiple-auto-increment",
                context,
                null,
                java.util.Set.of(DatabasePlatform.MYSQL)));

        assertTrue(entries.containsKey("manifest.json"));
        assertFalse(entries.keySet().stream().anyMatch(name -> name.endsWith(".mysql.sql")));
        assertFalse(entries.keySet().stream().anyMatch(name -> name.endsWith(".run-all.sql")));

        ArtifactDescriptor blockedDdl = context.ledger().snapshot().stream()
                .filter(descriptor -> descriptor.type() == ArtifactType.DDL)
                .filter(descriptor -> descriptor.platform() == DatabasePlatform.MYSQL)
                .filter(descriptor -> descriptor.status() == ArtifactStatus.BLOCKED)
                .findFirst()
                .orElseThrow();
        assertTrue(blockedDdl.logicalName().contains("DPS2.DEPOSIT_ACCOUNT_EXT_REGISTRY"));
        assertTrue(blockedDdl.outcomeReason().contains("PER_TABLE_DDL_BLOCKED"));
        assertTrue(blockedDdl.outcomeReason().contains("MYSQL_MULTIPLE_AUTO_INCREMENT"));
        assertTrue(blockedDdl.outcomeReason().contains("permits only one AUTO_INCREMENT column per table"));

        JsonNode manifest = objectMapper.readTree(entries.get("manifest.json"));
        assertEquals("PARTIAL_SUCCESS", manifest.path("requestStatus").asText());
        assertEquals(0, manifest.path("artifactOutcomes").path("failed").asInt());
        assertTrue(manifest.path("artifactOutcomes").path("blocked").asInt() >= 2,
                "per-table DDL and MySQL run-all should be blocked, not failed");
    }

    @Test
    void blocksCanonicalValidationErrorPerTableAndRunAllAcrossSelectedPlatforms() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        EaGenerationOrchestrator orchestrator = orchestrator(objectMapper, emptyResolver(), "DPS2");
        ArtifactGenerationContext context = context("ea-canonical-validation-error.xml");

        Column statusCode = new Column(
                Identifier.of("REGISTRATION_STATUS_CODE"),
                DataType.varchar("VARCHAR2", 20),
                false, null, Description.empty(), true, 1);
        Table table = Table.builder("DPS2", "DEPOSIT_ACCOUNT_EXT_REGISTRY")
                .addColumn(statusCode)
                .build();
        ValidationIssue issue = new ValidationIssue(
                "ERROR",
                "NON_NUMERIC_IDENTITY_COLUMN",
                "tables.DEPOSIT_ACCOUNT_EXT_REGISTRY.columns.REGISTRATION_STATUS_CODE",
                "Identity is explicitly attached to non-numeric datatype VARCHAR2.");
        PreparedSchema prepared = new PreparedSchema(
                DatabaseSchema.builder("DPS2").addTable(table).build(),
                new ValidationReport(false, List.of(issue)));

        Map<String, byte[]> entries = unzip(orchestrator.generate(
                prepared,
                "ea-canonical-validation-error",
                context,
                null,
                java.util.Set.of(DatabasePlatform.ORACLE, DatabasePlatform.MYSQL)));

        assertTrue(entries.containsKey("manifest.json"));
        assertFalse(entries.keySet().stream().anyMatch(name -> name.endsWith(".oracle.sql")));
        assertFalse(entries.keySet().stream().anyMatch(name -> name.endsWith(".mysql.sql")));
        assertFalse(entries.keySet().stream().anyMatch(name -> name.endsWith(".run-all.sql")));

        List<ArtifactDescriptor> blockedDdl = context.ledger().snapshot().stream()
                .filter(descriptor -> descriptor.type() == ArtifactType.DDL)
                .filter(descriptor -> descriptor.status() == ArtifactStatus.BLOCKED)
                .toList();
        assertEquals(2, blockedDdl.size());
        assertTrue(blockedDdl.stream().allMatch(descriptor ->
                descriptor.outcomeReason().contains("NON_NUMERIC_IDENTITY_COLUMN")));

        List<ArtifactDescriptor> blockedRunAll = context.ledger().snapshot().stream()
                .filter(descriptor -> descriptor.type() == ArtifactType.RUN_SCRIPT)
                .filter(descriptor -> descriptor.status() == ArtifactStatus.BLOCKED)
                .toList();
        assertEquals(2, blockedRunAll.size());
        assertTrue(blockedRunAll.stream().allMatch(descriptor ->
                descriptor.outcomeReason().contains("CANONICAL_VALIDATION_ERROR")
                        && descriptor.outcomeReason().contains("NON_NUMERIC_IDENTITY_COLUMN")));

        List<ArtifactDescriptor> blockedMigrations = context.ledger().snapshot().stream()
                .filter(descriptor -> descriptor.type() == ArtifactType.MIGRATION)
                .filter(descriptor -> descriptor.status() == ArtifactStatus.BLOCKED)
                .toList();
        assertEquals(2, blockedMigrations.size());
        assertTrue(blockedMigrations.stream().allMatch(descriptor ->
                descriptor.outcomeReason().contains("CANONICAL_VALIDATION_ERROR")
                        && descriptor.outcomeReason().contains("NON_NUMERIC_IDENTITY_COLUMN")));

        JsonNode manifest = objectMapper.readTree(entries.get("manifest.json"));
        assertEquals("PARTIAL_SUCCESS", manifest.path("requestStatus").asText());
        assertEquals(0, manifest.path("artifactOutcomes").path("failed").asInt());
    }

    @Test
    void rendersDb2LuwTimestampFallbackWithoutBlockingEaGeneration() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        EaGenerationOrchestrator orchestrator = orchestrator(objectMapper, emptyResolver(), "PST");
        ArtifactGenerationContext context = context("ea-db2luw-tstz.xml");

        Column identifier = new Column(
                Identifier.of("IDENTIFIER"),
                DataType.numeric("NUMBER", 19, 0),
                false, null, Description.empty(), false, 1);
        Column receivedAt = new Column(
                Identifier.of("RECEIVED_AT"),
                DataType.simple("TIMESTAMP_WITH_TIME_ZONE"),
                true, null, Description.empty(), false, 2);
        Table table = Table.builder("PST", "POSTING_INSTRUCTIONS")
                .addColumn(identifier)
                .addColumn(receivedAt)
                .primaryKey(new PrimaryKey(
                        Identifier.of("PK_POSTING_INSTRUCTIONS"),
                        List.of(Identifier.of("IDENTIFIER"))))
                .build();
        PreparedSchema prepared = new PreparedSchema(
                DatabaseSchema.builder("PST").addTable(table).build(),
                new ValidationReport(true, List.of()));

        Map<String, byte[]> entries = unzip(orchestrator.generate(
                prepared,
                "ea-db2luw-tstz",
                context,
                null,
                java.util.Set.of(DatabasePlatform.DB2_LUW)));

        assertTrue(entries.containsKey("manifest.json"));
        String ddl = entries.entrySet().stream()
                .filter(entry -> entry.getKey().endsWith(".db2luw.sql"))
                .filter(entry -> entry.getKey().contains("POSTING_INSTRUCTIONS"))
                .map(entry -> new String(entry.getValue(), java.nio.charset.StandardCharsets.UTF_8))
                .findFirst().orElseThrow();
        assertTrue(ddl.contains("RECEIVED_AT TIMESTAMP"), ddl);
        assertTrue(ddl.contains("DB2_LUW_TIMEZONE_TIMESTAMP_FALLBACK"), ddl);
        assertTrue(context.ledger().snapshot().stream()
                .anyMatch(descriptor -> descriptor.type() == ArtifactType.DDL
                        && descriptor.platform() == DatabasePlatform.DB2_LUW
                        && descriptor.status() == ArtifactStatus.GENERATED));

        JsonNode manifest = objectMapper.readTree(entries.get("manifest.json"));
        assertEquals("SUCCESS", manifest.path("requestStatus").asText());
        assertEquals(0, manifest.path("artifactOutcomes").path("failed").asInt());
    }

    @Test
    void reportsOnlyTrueCycleMembersAndKeepsDownstreamTablesOutOfCycleList() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        EaGenerationOrchestrator orchestrator = orchestrator(objectMapper, emptyResolver(), "TST");
        PreparedSchema prepared = orchestrator.prepare(cycleFile(), "ea-cycle.xml", null);
        Map<String, byte[]> entries = unzip(orchestrator.generate(
                prepared,
                "ea-cycle",
                context("ea-cycle.xml"),
                null,
                java.util.Set.of(DatabasePlatform.ORACLE)));

        JsonNode manifest = objectMapper.readTree(entries.get("manifest.json"));
        JsonNode cyclic = manifest.path("extensions").path("enterpriseArchitect").path("cyclicTables");
        assertEquals(2, cyclic.size());
        String cyclicText = cyclic.toString();
        assertTrue(cyclicText.contains("TST.A"));
        assertTrue(cyclicText.contains("TST.B"));
        assertFalse(cyclicText.contains("TST.C"));
    }

    @Test
    void preservesApiSchemaOverrideAndPostgreSqlEaLowercaseNaming() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        EaGenerationOrchestrator orchestrator = orchestrator(objectMapper, emptyResolver(), "FEE");
        MockMultipartFile file = sampleFile();

        PreparedSchema prepared = orchestrator.prepare(file, "ea-sample.xml", "API_SCHEMA");
        Map<String, byte[]> entries = unzip(orchestrator.generate(
                prepared, "ea-sample", context("ea-sample.xml")));

        assertTrue(entries.containsKey(
                "ddl/oracle/API_SCHEMA.REGULATORY_RULE_" + TIMESTAMP + ".oracle.sql"));
        assertTrue(entries.containsKey(
                "ddl/postgresql/api_schema.regulatory_rule_" + TIMESTAMP + ".postgresql.sql"));
        assertFalse(entries.containsKey(
                "ddl/postgresql/API_SCHEMA.REGULATORY_RULE_" + TIMESTAMP + ".postgresql.sql"));
    }

    @Test
    void preservesLegacyRunScriptLedgerProducerAcrossAllRegisteredPlatforms() throws Exception {
        EaGenerationOrchestrator orchestrator = orchestrator(
                new ObjectMapper(), emptyResolver(), "FEE");
        MockMultipartFile file = sampleFile();
        PreparedSchema prepared = orchestrator.prepare(file, "ea-sample.xml", null);
        ArtifactGenerationContext context = context("ea-sample.xml");

        orchestrator.generate(prepared, "ea-sample", context);

        List<ArtifactDescriptor> runScripts = context.ledger().snapshot().stream()
                .filter(descriptor -> descriptor.type() == ArtifactType.RUN_SCRIPT)
                .toList();
        assertEquals(DatabasePlatform.values().length, runScripts.size());
        assertTrue(runScripts.stream().allMatch(descriptor ->
                "SchemaForgeApiService".equals(descriptor.provenance().producer())));
        assertEquals(DatabasePlatform.values().length,
                runScripts.stream().map(ArtifactDescriptor::platform).distinct().count());
    }


    @Test
    void usesExplicitOnlyIdentityByDefaultAndAllowsRequestCompatibilityOverride() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <XMI xmi.version="1.1" xmlns:UML="omg.org/UML1.3">
                  <XMI.content>
                    <UML:Model name="Identity Policy" xmi.id="MODEL_1">
                      <UML:Namespace.ownedElement>
                        <UML:Class name="ACCOUNT" xmi.id="TABLE_1" stereotype="table">
                          <UML:Classifier.feature>
                            <UML:Attribute name="ACCOUNT_ID" stereotype="column" type="NUMBER(12,0)">
                              <UML:ModelElement.taggedValue>
                                <UML:TaggedValue tag="notnull" value="true"/>
                                <UML:TaggedValue tag="position" value="0"/>
                              </UML:ModelElement.taggedValue>
                            </UML:Attribute>
                            <UML:Operation name="PK_ACCOUNT" stereotype="PK">
                              <UML:BehavioralFeature.parameter>
                                <UML:Parameter name="ACCOUNT_ID" kind="in"/>
                              </UML:BehavioralFeature.parameter>
                            </UML:Operation>
                          </UML:Classifier.feature>
                        </UML:Class>
                      </UML:Namespace.ownedElement>
                    </UML:Model>
                  </XMI.content>
                </XMI>
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "identity-policy.xmi", "application/xml",
                xml.getBytes(StandardCharsets.UTF_8));
        EaGenerationOrchestrator orchestrator = orchestrator(
                new ObjectMapper(), emptyResolver(), "COL");

        PreparedSchema strict = orchestrator.prepare(file, "identity-policy.xmi", null);
        assertFalse(strict.schema().findTable("ACCOUNT").orElseThrow()
                .findColumn("ACCOUNT_ID").orElseThrow().identity());
        assertEquals("EXPLICIT_ONLY",
                strict.schema().metadata().get("source.eaPrimaryKeyIdentityPolicy"));

        PreparedSchema compatibility = orchestrator.prepare(
                file, "identity-policy.xmi", null, null, true);
        assertTrue(compatibility.schema().findTable("ACCOUNT").orElseThrow()
                .findColumn("ACCOUNT_ID").orElseThrow().identity());
        assertEquals("PK_INFERENCE_COMPATIBILITY",
                compatibility.schema().metadata().get("source.eaPrimaryKeyIdentityPolicy"));
    }

    private static EaGenerationOrchestrator orchestrator(
            ObjectMapper objectMapper,
            MetadataRepositoryResolver resolver,
            String defaultSchema) {
        SpellCheckProperties spellCheck = SpellCheckProperties.defaults();
        spellCheck.setEnabled(false);
        GrantProperties grantProperties = GrantProperties.defaults();
        EaImportProperties ea = EaImportProperties.defaults();
        ea.setDefaultSchema(defaultSchema);
        ArtifactNamingPolicy namingPolicy = new ArtifactNamingPolicy();
        DiagramArtifactProducer diagramProducer = new DiagramArtifactProducer(namingPolicy);
        MigrationArtifactProducer migrationProducer = new MigrationArtifactProducer(namingPolicy);
        ComparisonArtifactProducer comparisonProducer = new ComparisonArtifactProducer(namingPolicy);
        CrudArtifactProducer crudProducer = new CrudArtifactProducer(
                namingPolicy, resolver, grantProperties);
        return new EaGenerationOrchestrator(
                new SchemaPreparationService(
                        AuditProperties.defaults(), grantProperties, spellCheck, objectMapper),
                resolver,
                ea,
                new ArtifactManifestWriter(objectMapper),
                namingPolicy,
                new ArtifactPackageBuilder(),
                diagramProducer,
                migrationProducer,
                comparisonProducer,
                crudProducer,
                new OracleDdlSanityChecker());
    }

    private static MetadataRepositoryResolver emptyResolver() {
        MetadataRepositoryResolver resolver = mock(MetadataRepositoryResolver.class);
        when(resolver.resolve(any(DatabasePlatform.class))).thenReturn(MetadataRepository.empty());
        return resolver;
    }

    private static MockMultipartFile sqlServerForeignKeyMismatchFile() throws Exception {
        String xml = Files.readString(TestSamplePaths.EA_SAMPLE, StandardCharsets.UTF_8);
        int tableStart = xml.indexOf("<UML:Class name=\"REGULATORY_RULE\"");
        int columnStart = xml.indexOf("<UML:Attribute name=\"FEE_VERSION_ID\">", tableStart);
        String precision5 = "<UML:TaggedValue tag=\"precision\" value=\"5\"/>";
        int precisionStart = xml.indexOf(precision5, columnStart);
        if (tableStart < 0 || columnStart < 0 || precisionStart < 0) {
            throw new IllegalStateException("EA sample FK precision marker was not found");
        }
        xml = xml.substring(0, precisionStart)
                + "<UML:TaggedValue tag=\"precision\" value=\"6\"/>"
                + xml.substring(precisionStart + precision5.length());
        return new MockMultipartFile(
                "file", "ea-sqlserver-fk-mismatch.xml", "application/xml",
                xml.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile sampleFile() throws Exception {
        return new MockMultipartFile(
                "file",
                TestSamplePaths.EA_SAMPLE.getFileName().toString(),
                "application/xml",
                Files.readAllBytes(TestSamplePaths.EA_SAMPLE));
    }


    private static MockMultipartFile cycleFile() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <XMI xmi.version="1.1" xmlns:UML="omg.org/UML1.3">
                  <XMI.content><UML:Model name="EA Model" xmi.id="MODEL"><UML:Namespace.ownedElement>
                    <UML:Class name="A" xmi.id="A"><UML:ModelElement.stereotype><UML:Stereotype name="table"/></UML:ModelElement.stereotype><UML:Classifier.feature>
                      <UML:Attribute name="ID"><UML:ModelElement.stereotype><UML:Stereotype name="column"/></UML:ModelElement.stereotype><UML:ModelElement.taggedValue><UML:TaggedValue tag="type" value="NUMBER"/><UML:TaggedValue tag="precision" value="19"/><UML:TaggedValue tag="scale" value="0"/><UML:TaggedValue tag="position" value="0"/><UML:TaggedValue tag="lowerBound" value="1"/></UML:ModelElement.taggedValue></UML:Attribute>
                      <UML:Attribute name="B_ID"><UML:ModelElement.stereotype><UML:Stereotype name="column"/></UML:ModelElement.stereotype><UML:ModelElement.taggedValue><UML:TaggedValue tag="type" value="NUMBER"/><UML:TaggedValue tag="precision" value="19"/><UML:TaggedValue tag="scale" value="0"/><UML:TaggedValue tag="position" value="1"/><UML:TaggedValue tag="lowerBound" value="1"/></UML:ModelElement.taggedValue></UML:Attribute>
                      <UML:Operation name="PK_A"><UML:ModelElement.stereotype><UML:Stereotype name="PK"/></UML:ModelElement.stereotype><UML:BehavioralFeature.parameter><UML:Parameter name="ID" kind="in"><UML:ModelElement.taggedValue><UML:TaggedValue tag="pos" value="0"/></UML:ModelElement.taggedValue></UML:Parameter></UML:BehavioralFeature.parameter></UML:Operation>
                      <UML:Operation name="FK_A_B"><UML:ModelElement.stereotype><UML:Stereotype name="FK"/></UML:ModelElement.stereotype><UML:BehavioralFeature.parameter><UML:Parameter name="B_ID" kind="in"><UML:ModelElement.taggedValue><UML:TaggedValue tag="pos" value="0"/></UML:ModelElement.taggedValue></UML:Parameter></UML:BehavioralFeature.parameter></UML:Operation>
                    </UML:Classifier.feature></UML:Class>
                    <UML:Class name="B" xmi.id="B"><UML:ModelElement.stereotype><UML:Stereotype name="table"/></UML:ModelElement.stereotype><UML:Classifier.feature>
                      <UML:Attribute name="ID"><UML:ModelElement.stereotype><UML:Stereotype name="column"/></UML:ModelElement.stereotype><UML:ModelElement.taggedValue><UML:TaggedValue tag="type" value="NUMBER"/><UML:TaggedValue tag="precision" value="19"/><UML:TaggedValue tag="scale" value="0"/><UML:TaggedValue tag="position" value="0"/><UML:TaggedValue tag="lowerBound" value="1"/></UML:ModelElement.taggedValue></UML:Attribute>
                      <UML:Attribute name="A_ID"><UML:ModelElement.stereotype><UML:Stereotype name="column"/></UML:ModelElement.stereotype><UML:ModelElement.taggedValue><UML:TaggedValue tag="type" value="NUMBER"/><UML:TaggedValue tag="precision" value="19"/><UML:TaggedValue tag="scale" value="0"/><UML:TaggedValue tag="position" value="1"/><UML:TaggedValue tag="lowerBound" value="1"/></UML:ModelElement.taggedValue></UML:Attribute>
                      <UML:Operation name="PK_B"><UML:ModelElement.stereotype><UML:Stereotype name="PK"/></UML:ModelElement.stereotype><UML:BehavioralFeature.parameter><UML:Parameter name="ID" kind="in"><UML:ModelElement.taggedValue><UML:TaggedValue tag="pos" value="0"/></UML:ModelElement.taggedValue></UML:Parameter></UML:BehavioralFeature.parameter></UML:Operation>
                      <UML:Operation name="FK_B_A"><UML:ModelElement.stereotype><UML:Stereotype name="FK"/></UML:ModelElement.stereotype><UML:BehavioralFeature.parameter><UML:Parameter name="A_ID" kind="in"><UML:ModelElement.taggedValue><UML:TaggedValue tag="pos" value="0"/></UML:ModelElement.taggedValue></UML:Parameter></UML:BehavioralFeature.parameter></UML:Operation>
                    </UML:Classifier.feature></UML:Class>
                    <UML:Class name="C" xmi.id="C"><UML:ModelElement.stereotype><UML:Stereotype name="table"/></UML:ModelElement.stereotype><UML:Classifier.feature>
                      <UML:Attribute name="ID"><UML:ModelElement.stereotype><UML:Stereotype name="column"/></UML:ModelElement.stereotype><UML:ModelElement.taggedValue><UML:TaggedValue tag="type" value="NUMBER"/><UML:TaggedValue tag="precision" value="19"/><UML:TaggedValue tag="scale" value="0"/><UML:TaggedValue tag="position" value="0"/><UML:TaggedValue tag="lowerBound" value="1"/></UML:ModelElement.taggedValue></UML:Attribute>
                      <UML:Attribute name="A_ID"><UML:ModelElement.stereotype><UML:Stereotype name="column"/></UML:ModelElement.stereotype><UML:ModelElement.taggedValue><UML:TaggedValue tag="type" value="NUMBER"/><UML:TaggedValue tag="precision" value="19"/><UML:TaggedValue tag="scale" value="0"/><UML:TaggedValue tag="position" value="1"/><UML:TaggedValue tag="lowerBound" value="1"/></UML:ModelElement.taggedValue></UML:Attribute>
                      <UML:Operation name="PK_C"><UML:ModelElement.stereotype><UML:Stereotype name="PK"/></UML:ModelElement.stereotype><UML:BehavioralFeature.parameter><UML:Parameter name="ID" kind="in"><UML:ModelElement.taggedValue><UML:TaggedValue tag="pos" value="0"/></UML:ModelElement.taggedValue></UML:Parameter></UML:BehavioralFeature.parameter></UML:Operation>
                      <UML:Operation name="FK_C_A"><UML:ModelElement.stereotype><UML:Stereotype name="FK"/></UML:ModelElement.stereotype><UML:BehavioralFeature.parameter><UML:Parameter name="A_ID" kind="in"><UML:ModelElement.taggedValue><UML:TaggedValue tag="pos" value="0"/></UML:ModelElement.taggedValue></UML:Parameter></UML:BehavioralFeature.parameter></UML:Operation>
                    </UML:Classifier.feature></UML:Class>
                    <UML:Association name="(B_ID = ID)" xmi.id="AB"><UML:ModelElement.stereotype><UML:Stereotype name="FK"/></UML:ModelElement.stereotype><UML:Association.connection><UML:AssociationEnd name="FK_A_B" type="A"><UML:ModelElement.taggedValue><UML:TaggedValue tag="ea_end" value="source"/></UML:ModelElement.taggedValue></UML:AssociationEnd><UML:AssociationEnd name="PK_B" type="B"><UML:ModelElement.taggedValue><UML:TaggedValue tag="ea_end" value="target"/></UML:ModelElement.taggedValue></UML:AssociationEnd></UML:Association.connection></UML:Association>
                    <UML:Association name="(A_ID = ID)" xmi.id="BA"><UML:ModelElement.stereotype><UML:Stereotype name="FK"/></UML:ModelElement.stereotype><UML:Association.connection><UML:AssociationEnd name="FK_B_A" type="B"><UML:ModelElement.taggedValue><UML:TaggedValue tag="ea_end" value="source"/></UML:ModelElement.taggedValue></UML:AssociationEnd><UML:AssociationEnd name="PK_A" type="A"><UML:ModelElement.taggedValue><UML:TaggedValue tag="ea_end" value="target"/></UML:ModelElement.taggedValue></UML:AssociationEnd></UML:Association.connection></UML:Association>
                    <UML:Association name="(A_ID = ID)" xmi.id="CA"><UML:ModelElement.stereotype><UML:Stereotype name="FK"/></UML:ModelElement.stereotype><UML:Association.connection><UML:AssociationEnd name="FK_C_A" type="C"><UML:ModelElement.taggedValue><UML:TaggedValue tag="ea_end" value="source"/></UML:ModelElement.taggedValue></UML:AssociationEnd><UML:AssociationEnd name="PK_A" type="A"><UML:ModelElement.taggedValue><UML:TaggedValue tag="ea_end" value="target"/></UML:ModelElement.taggedValue></UML:AssociationEnd></UML:Association.connection></UML:Association>
                  </UML:Namespace.ownedElement></UML:Model></XMI.content>
                </XMI>
                """;
        return new MockMultipartFile("file", "ea-cycle.xml", "application/xml", xml.getBytes(StandardCharsets.UTF_8));
    }

    private static ArtifactGenerationContext context(String sourceName) {
        return ArtifactGenerationContext.create(
                ArtifactOrigin.ENTERPRISE_ARCHITECT,
                sourceName,
                TIMESTAMP,
                OffsetDateTime.parse("2026-08-23T05:30:00-07:00"));
    }

    private static Map<String, byte[]> unzip(byte[] zipBytes) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (!entry.isDirectory()) entries.put(entry.getName(), input.readAllBytes());
            }
        }
        return entries;
    }
}
