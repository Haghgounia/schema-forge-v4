package com.behsazan.schemaforge.specification.parser.ea;

import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Table;
import org.junit.jupiter.api.Test;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

class EnterpriseArchitectIamCheckProseRegressionTest {
    @Test
    void recoversOnlyThreeUnambiguousRowLocalProseRulesAndRetainsThreeUnresolved() throws Exception {
        try (var input = getClass().getResourceAsStream("/iam-target-tagged-fk-xmi21.xml")) {
            assertNotNull(input);
            DatabaseSchema schema = new EnterpriseArchitectXmlParser("IAM")
                    .parse("IAM_Target_Data_Model_EA_XMI_2_1.xml", input, "IAM");
            assertEquals(35, schema.tables().stream().mapToInt(t -> t.foreignKeys().size()).sum());
            assertEquals(19, schema.tables().size());
            assertCheck(schema, "ACCESS_APPROVALS", "CK_ACCESS_APPROVALS_2", "APPROVAL_STATUS_CODE <> 'PENDING'");
            assertCheck(schema, "ACCESS_REVIEW_ITEMS", "CK_ACCESS_REVIEW_ITEM_", "DECISION_CODE IS NOT NULL");
            assertCheck(schema, "APPLICATIONS", "CK_APPLICATIONS_2", "OWNER_ENTITY_ID IS NOT NULL");
            String warnings = schema.metadata().getOrDefault("recovery.warnings", "");
            assertEquals(3, warnings.lines().filter(line -> line.contains("EA_CHECK_EXPRESSION_UNRESOLVED|")).count(), warnings);
            assertEquals(3, warnings.lines().filter(line -> line.contains("EA_CHECK_EXPRESSION_RECOVERED_FROM_PROSE|")).count(), warnings);
        }
    }

    private static void assertCheck(DatabaseSchema schema, String tableName, String checkNamePrefix, String fragment) {
        Table table = schema.tables().stream().filter(t -> t.qualifiedName().name().normalized().equals(tableName))
                .findFirst().orElseThrow();
        String checks = table.checkConstraints().stream()
                .map(c -> c.name().normalized() + ": " + c.expression())
                .collect(Collectors.joining("\n"));
        // The canonical normalizer assigns physical CHK_* names, so the EA
        // operation name (CK_*) must not be used to select the constraint.
        assertTrue(checks.contains(fragment), tableName + " (EA " + checkNamePrefix + "): " + checks);
        assertFalse(checks.toLowerCase().contains(" iff "), checks);
    }
}
