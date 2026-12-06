package com.behsazan.schemaforge.specification.parser.ea;

import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class EnterpriseArchitectIamTaggedFkRegressionTest {
    @Test
    void importsAllThirtyFiveTaggedForeignKeysWithoutGuessingByConnectorName() throws Exception {
        try (var input = getClass().getResourceAsStream("/iam-target-tagged-fk-xmi21.xml")) {
            assertNotNull(input);
            DatabaseSchema schema = new EnterpriseArchitectXmlParser("IAM")
                    .parse("IAM_Target_Data_Model_EA_XMI_2_1.xml", input, "IAM");
            assertEquals(19, schema.tables().size());
            assertEquals(157, schema.tables().stream().mapToInt(t -> t.columns().size()).sum());
            assertEquals(19, schema.tables().stream().filter(t -> t.primaryKey().isPresent()).count());
            assertEquals(35, schema.tables().stream().mapToInt(t -> t.foreignKeys().size()).sum());
            String warnings = schema.metadata().getOrDefault("recovery.warnings", "");
            assertFalse(warnings.contains("EA_FK_ASSOCIATION_NOT_FOUND"), warnings);
            assertFalse(warnings.contains("EA_FK_ASSOCIATION_CONFLICT"), warnings);
            assertFalse(warnings.contains("EA_FK_COLUMNS_UNRESOLVED"), warnings);
        }
    }

    @Test
    void rejectsTaggedFkWhenReferencedColumnIsNotDeclaredKey() throws Exception {
        String xml;
        try (var input = getClass().getResourceAsStream("/iam-target-tagged-fk-xmi21.xml")) {
            assertNotNull(input);
            xml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String tag = "name=\"PKColumns\" value=\"PRINCIPAL_ID\"";
        assertTrue(xml.contains(tag));
        String corrupted = xml.replaceFirst(tag, "name=\"PKColumns\" value=\"NOT_A_KEY\"");
        var input = new ByteArrayInputStream(corrupted.getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () ->
                new EnterpriseArchitectXmlParser("IAM")
                        .parse("iam-corrupted.xml", input, "IAM"));
    }
}
