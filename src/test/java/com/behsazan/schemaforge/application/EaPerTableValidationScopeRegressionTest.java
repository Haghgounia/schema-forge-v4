package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactNamingPolicy;
import com.behsazan.schemaforge.artifact.ArtifactOrigin;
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
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import com.behsazan.schemaforge.validation.oracle.OracleDdlSanityChecker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Regression for model-wide EA recovery findings leaking into unrelated per-table SQL. */
class EaPerTableValidationScopeRegressionTest {
    private static final String TIMESTAMP = "20261114_110000_000";
    private static final String CODE = "EA_FK_ASSOCIATION_CONFLICT";
    private static final String PARTY_CONFLICT = CODE
            + "|table=PARTY_RELATIONSHIPS|foreignKey=FK_PARTY_RELATIONSHI"
            + "|associationCount=2|associations=PARTY_RELATIONSHIP_TYPES[RELATIONSHIP_TYPE_ID->PARTY_RELATIONSHIP_TYPE_ID];"
            + "PARTY_RELATIONSHIP_STATUSES[RELATIONSHIP_STATUS_ID->PARTY_RELATIONSHIP_STATUS_ID]";
    private static final String ORG_CONFLICT = CODE
            + "|table=ORGANIZATIONS|foreignKey=FK_ORGANIZATIONS_KIND"
            + "|associationCount=2|associations=ORGANIZATION_KINDS[ORGANIZATION_KIND_ID->ORGANIZATION_KIND_ID];"
            + "ORGANIZATION_SIZES[ORGANIZATION_SIZE_ID->ORGANIZATION_SIZE_ID]";

    @Test
    void recoveryWarningsAreTableScopedByExactTableTag() {
        Table genders = table("GENDERS", "GENDER_ID");
        String warnings = String.join("\n",
                PARTY_CONFLICT,
                "EA_FK_ASSOCIATION_NOT_FOUND|table=XCIF.GENDERS|foreignKey=FK_GENDERS_REFERENCE",
                "EA_FK_ASSOCIATION_NOT_FOUND|TABLE=genders|foreignKey=FK_GENDERS_OTHER",
                "GLOBAL_NOTE|raw=unscoped source issue",
                ORG_CONFLICT);
        String scoped = EaGenerationOrchestrator.recoveryWarningsForTable(warnings, genders);
        assertFalse(scoped.contains("PARTY_RELATIONSHIPS"));
        assertFalse(scoped.contains("ORGANIZATIONS"));
        assertTrue(scoped.contains("FK_GENDERS_REFERENCE"));
        assertTrue(scoped.contains("FK_GENDERS_OTHER"));
        assertTrue(scoped.contains("GLOBAL_NOTE"));
        assertEquals(3, scoped.lines().count());
    }

    @Test
    void isolatesPerTableDdlAcrossAllSevenDbmsButRetainsModelIssuesInRunAllAndJson() throws Exception {
        String recovery = PARTY_CONFLICT + "\n" + ORG_CONFLICT;
        DatabaseSchema schema = DatabaseSchema.builder("XCIF")
                .metadata("source.fileName", "customer-ea.xml")
                .metadata("recovery.warnings", recovery)
                .addTable(table("GENDERS", "GENDER_ID"))
                .addTable(table("PARTY_RELATIONSHIPS", "PARTY_RELATIONSHIP_ID"))
                .addTable(table("ORGANIZATIONS", "ORGANIZATION_ID"))
                .build();
        PreparedSchema prepared = new PreparedSchema(schema, new ValidationReport(true, List.of()));
        ArtifactGenerationContext context = ArtifactGenerationContext.create(
                ArtifactOrigin.ENTERPRISE_ARCHITECT, "customer-ea.xml", TIMESTAMP,
                OffsetDateTime.parse("2026-11-14T11:00:00+03:30"));
        byte[] zip = orchestrator().generate(
                prepared, "customer-ea", context, null, EnumSet.allOf(DatabasePlatform.class));
        Map<String, byte[]> files = unzip(zip);

        for (DatabasePlatform platform : DatabasePlatform.values()) {
            String genders = artifact(files, "ddl/" + platform.commandLineName() + "/",
                    "GENDERS", "." + platform.commandLineName() + ".sql");
            String party = artifact(files, "ddl/" + platform.commandLineName() + "/",
                    "PARTY_RELATIONSHIPS", "." + platform.commandLineName() + ".sql");
            String org = artifact(files, "ddl/" + platform.commandLineName() + "/",
                    "ORGANIZATIONS", "." + platform.commandLineName() + ".sql");
            String runAll = artifact(files, "scripts/" + platform.commandLineName() + "/",
                    "CUSTOMER-EA", "." + platform.commandLineName() + ".run-all.sql");

            assertTrue(genders.contains("CREATE TABLE"), platform.toString());
            assertEquals(0, occurrences(genders, CODE), platform + ": GENDERS must not inherit either FK conflict");
            assertEquals(1, occurrences(party, CODE), platform + ": PARTY must show its own conflict once");
            assertTrue(party.contains("tables.PARTY_RELATIONSHIPS.foreignKeys."), platform.toString());
            assertFalse(party.contains("tables.ORGANIZATIONS.foreignKeys."), platform.toString());
            assertEquals(1, occurrences(org, CODE), platform + ": ORGANIZATIONS must show its own conflict once");
            assertFalse(org.contains("tables.PARTY_RELATIONSHIPS.foreignKeys."), platform.toString());

            assertEquals(2, occurrences(runAll, CODE), platform + ": run-all must document both source conflicts");
            assertTrue(runAll.contains("-- SchemaForge EA import findings (model-wide): 2"));
            assertTrue(runAll.contains("-- [ERROR] " + CODE));
            assertTrue(runAll.contains("CREATE TABLE"), platform.toString());
        }

        String json = files.entrySet().stream()
                .filter(entry -> entry.getKey().endsWith(".json") && !entry.getKey().equals("manifest.json"))
                .map(entry -> new String(entry.getValue(), StandardCharsets.UTF_8))
                .filter(content -> content.contains(CODE))
                .findFirst().orElseThrow();
        assertTrue(json.contains("tables.PARTY_RELATIONSHIPS.foreignKeys."));
        assertTrue(json.contains("tables.ORGANIZATIONS.foreignKeys."));
        assertEquals(recovery, prepared.schema().metadata().get("recovery.warnings"),
                "per-table filtering must not mutate full-model evidence");
    }

    private static Table table(String name, String identifier) {
        Column id = new Column(Identifier.of(identifier), DataType.numeric("NUMBER", 9, 0),
                false, null, Description.empty(), false, 1);
        return Table.builder("XCIF", name)
                .addColumn(id)
                .primaryKey(new PrimaryKey(Identifier.of("PK_" + name), List.of(Identifier.of(identifier))))
                .build();
    }

    private static EaGenerationOrchestrator orchestrator() {
        ObjectMapper mapper = new ObjectMapper();
        MetadataRepositoryResolver resolver = mock(MetadataRepositoryResolver.class);
        when(resolver.resolve(any(DatabasePlatform.class))).thenReturn(MetadataRepository.empty());
        SpellCheckProperties spelling = SpellCheckProperties.defaults();
        spelling.setEnabled(false);
        GrantProperties grants = GrantProperties.defaults();
        EaImportProperties ea = EaImportProperties.defaults();
        ea.setDefaultSchema("XCIF");
        ArtifactNamingPolicy naming = new ArtifactNamingPolicy();
        return new EaGenerationOrchestrator(
                new SchemaPreparationService(AuditProperties.defaults(), grants, spelling, mapper),
                resolver, ea, new ArtifactManifestWriter(mapper), naming,
                new ArtifactPackageBuilder(), new DiagramArtifactProducer(naming),
                new MigrationArtifactProducer(naming), new ComparisonArtifactProducer(naming),
                new CrudArtifactProducer(naming, resolver, grants),
                new OracleDdlSanityChecker());
    }

    private static int occurrences(String haystack, String needle) {
        return haystack.split(java.util.regex.Pattern.quote(needle), -1).length - 1;
    }

    private static String artifact(Map<String, byte[]> files, String folder, String token, String suffix) {
        return files.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(folder))
                .filter(entry -> entry.getKey().toUpperCase(Locale.ROOT).contains(token))
                .filter(entry -> entry.getKey().endsWith(suffix))
                .map(entry -> new String(entry.getValue(), StandardCharsets.UTF_8))
                .findFirst().orElseThrow(() -> new AssertionError("Missing generated artifact " + folder + token + suffix));
    }

    private static Map<String, byte[]> unzip(byte[] zipBytes) throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (!entry.isDirectory()) files.put(entry.getName(), input.readAllBytes());
            }
        }
        return files;
    }
}
