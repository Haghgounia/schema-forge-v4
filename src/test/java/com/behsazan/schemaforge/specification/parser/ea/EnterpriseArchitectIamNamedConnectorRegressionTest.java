package com.behsazan.schemaforge.specification.parser.ea;

import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Reproduces EA XMI 2.1 with full (not truncated) FK connector names and tag-based mappings. */
class EnterpriseArchitectIamNamedConnectorRegressionTest {
    private static final String OLD_FK_NAME = "name=\"FK_IDENTITY_LI_PRINCIPALS\"";
    private static final String NAMED_FK = "name=\"FK_IDENTITY_LINKS_PRINCIPAL_1\"";
    private static final String OLD_CHECK =
            "PRINCIPAL_UUID must satisfy canonical lower-case UUID format (application and DB validation)";
    private static final String SQL_CHECK =
            "REGEXP_LIKE(PRINCIPAL_UUID, '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$', 'c')";

    @Test
    void importsNamedTaggedFkAndPreservesExplicitOracleRegexpCheck() throws Exception {
        String source = existingFixture();
        assertTrue(source.contains(OLD_FK_NAME));
        assertTrue(source.contains(OLD_CHECK));
        String input = source.replace(OLD_FK_NAME, NAMED_FK).replace(OLD_CHECK, SQL_CHECK);
        DatabaseSchema schema = parse(input);
        assertEquals(19, schema.tables().size());
        assertEquals(157, schema.tables().stream().mapToInt(t -> t.columns().size()).sum());
        assertEquals(19, schema.tables().stream().filter(t -> t.primaryKey().isPresent()).count());
        assertEquals(35, schema.tables().stream().mapToInt(t -> t.foreignKeys().size()).sum());
        assertEquals(26, schema.tables().stream().mapToInt(t -> t.checkConstraints().size()).sum());
        String checks = schema.tables().stream()
                .filter(t -> t.qualifiedName().name().normalized().equals("PRINCIPALS"))
                .findFirst().orElseThrow().checkConstraints().toString();
        assertTrue(checks.contains(SQL_CHECK), checks);
        String warnings = schema.metadata().getOrDefault("recovery.warnings", "");
        assertFalse(warnings.contains("EA_FK_ASSOCIATION_NOT_FOUND"), warnings);
        assertFalse(warnings.contains("EA_FK_ASSOCIATION_CONFLICT"), warnings);
        assertFalse(warnings.contains("EA_CHECK_EXPRESSION_UNRESOLVED|table=PRINCIPALS|check=CK_PRINCIPALS_2"), warnings);
    }

    @Test
    void rejectsIncompleteExplicitFkColumnTagsEvenWhenConnectorNameMatches() throws Exception {
        String source = existingFixture();
        String original = "name=\"PKColumns\" value=\"PRINCIPAL_ID\"";
        assertTrue(source.contains(original));
        String input = source.replace(OLD_FK_NAME, NAMED_FK)
                .replaceFirst(original, "name=\"PKColumns\" value=\"\"");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> parse(input));
        assertTrue(error.getMessage().contains("tagged FK mapping incomplete"), error.getMessage());
    }

    @Test
    void rejectsContradictoryPortableDocumentationWhenExplicitTagsExist() throws Exception {
        String source = existingFixture();
        String oldDocumentation = "IDENTITY_LINKS(PRINCIPAL_ID) references PRINCIPALS(PRINCIPAL_ID)";
        assertTrue(source.contains(oldDocumentation));
        String input = source.replace(OLD_FK_NAME, NAMED_FK)
                .replace(oldDocumentation, "IDENTITY_LINKS.PRINCIPAL_ID -> PRINCIPALS.NOT_A_KEY");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> parse(input));
        assertTrue(error.getMessage().contains("conflicting FK evidence"), error.getMessage());
    }

    private static DatabaseSchema parse(String xml) {
        return new EnterpriseArchitectXmlParser("IAM")
                .parse("iam-target-tagged-fk-xmi21.xml",
                        new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "IAM");
    }

    private static String existingFixture() throws Exception {
        try (var input = EnterpriseArchitectIamNamedConnectorRegressionTest.class
                .getResourceAsStream("/iam-target-tagged-fk-xmi21.xml")) {
            assertNotNull(input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
