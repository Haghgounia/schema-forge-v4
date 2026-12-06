package com.behsazan.schemaforge.specification.parser.ea;

import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.generation.issue.SqlIssueCatalog;
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** EA constraint consistency: duplicate UNIQUE, FK target mapping, and source GUID audit. */
class EaConstraintConsistencyRegressionTest {

    @Test
    void equivalentUniqueKeysCollapseWithoutChangingTheFkTarget() {
        DatabaseSchema schema = parseFixture(true, false, false);
        var parent = schema.findTable("PARENT").orElseThrow();
        var child = schema.findTable("CHILD").orElseThrow();
        assertEquals(1, parent.uniqueKeys().size());
        assertEquals(List.of("ALT"), parent.uniqueKeys().getFirst().columns().stream()
                .map(column -> column.value()).toList());
        assertEquals(1, child.foreignKeys().size());
        assertEquals("ALT", child.foreignKeys().getFirst().referencedColumns().getFirst().value());
        assertEquals("PARENT", child.foreignKeys().getFirst().referencedTable().name().value());
        String warnings = schema.metadata().getOrDefault("recovery.warnings", "");
        assertTrue(warnings.contains("EA_DUPLICATE_UNIQUE_KEY_COLLAPSED|table=PARENT|"));
        assertTrue(warnings.contains("EA_FK_TARGET_KEY_MAPPING_RECOVERED|table=CHILD|"));
        var issues = SqlIssueCatalog.from(schema, new ValidationReport(true, List.of())).all();
        assertEquals(1, issues.stream().filter(issue ->
                "EA_DUPLICATE_UNIQUE_KEY_COLLAPSED".equals(issue.code())).count());
        assertEquals(1, issues.stream().filter(issue ->
                "EA_FK_TARGET_KEY_MAPPING_RECOVERED".equals(issue.code())).count());
        assertFalse(issues.stream().anyMatch(issue -> "ERROR".equals(issue.severity())));
    }

    @Test
    void explicitTargetColumnWithoutMatchingUniqueKeyFailsClosed() {
        DatabaseSchema schema = parseFixture(false, false, false);
        assertEquals(0, schema.findTable("CHILD").orElseThrow().foreignKeys().size());
        assertTrue(schema.metadata().getOrDefault("recovery.warnings", "")
                .contains("EA_FK_TARGET_KEY_MAPPING_CONFLICT|table=CHILD|"));
        var issues = SqlIssueCatalog.from(schema, new ValidationReport(true, List.of())).all();
        assertTrue(issues.stream().anyMatch(issue ->
                "EA_FK_TARGET_KEY_MAPPING_CONFLICT".equals(issue.code())
                        && "ERROR".equals(issue.severity())));
    }

    @Test
    void matchingDeclaredPkLeavesForeignKeyUnchanged() {
        DatabaseSchema schema = parseFixture(true, true, false);
        assertEquals("ID", schema.findTable("CHILD").orElseThrow().foreignKeys()
                .getFirst().referencedColumns().getFirst().value());
        assertFalse(schema.metadata().getOrDefault("recovery.warnings", "")
                .contains("EA_FK_TARGET_KEY_MAPPING_RECOVERED|"));
    }

    @Test
    void conflictingUniqueEnforcementPoliciesFailClosed() {
        boolean failedClosed = false;
        try {
            parseFixture(true, false, true);
        } catch (IllegalArgumentException exception) {
            failedClosed = exception.getMessage() != null
                    && exception.getMessage().contains("EA_UNIQUE_KEY_DEFINITION_CONFLICT|table=PARENT");
        }
        assertTrue(failedClosed, "Conflicting UNIQUE enforcement policies must not be collapsed");
    }

    @Test
    void fixedCustomerModelHasFullFkCoverageAndNoDuplicatePhysicalUniqueKeys() throws Exception {
        String source = System.getProperty("schemaforge.ea.customer.xmi", "");
        assumeTrue(!source.isBlank(), "Opt in with -Dschemaforge.ea.customer.xmi=...");
        try (InputStream in = Files.newInputStream(Path.of(source))) {
            DatabaseSchema schema = new EnterpriseArchitectXmlParser("XCIF")
                    .parse("customer-fixed.xmi", in, "XCIF");
            assertEquals(356, schema.tables().size());
            assertEquals(2418, schema.tables().stream().mapToInt(t -> t.columns().size()).sum());
            assertEquals(573, schema.tables().stream().mapToInt(t -> t.foreignKeys().size()).sum());
            assertEquals(255, schema.tables().stream().mapToInt(t -> t.uniqueKeys().size()).sum());

            Map<String, Long> counts = schema.metadata().getOrDefault("recovery.warnings", "")
                    .lines().filter(line -> !line.isBlank())
                    .collect(Collectors.groupingBy(line -> line.split("\\|", 2)[0],
                            Collectors.counting()));
            assertEquals(4L, counts.getOrDefault("EA_DUPLICATE_UNIQUE_KEY_COLLAPSED", 0L));
            assertEquals(5L, counts.getOrDefault("EA_FK_TARGET_KEY_MAPPING_RECOVERED", 0L));
            assertEquals(18L, counts.getOrDefault("EA_FK_OPERATION_GUID_REUSED", 0L));
            assertEquals(0L, counts.getOrDefault("EA_FK_TARGET_KEY_MAPPING_CONFLICT", 0L));
            assertEquals(0L, counts.getOrDefault("EA_FK_ASSOCIATION_CONFLICT", 0L));

            for (var table : schema.tables()) {
                Set<String> uniqueNames = table.uniqueKeys().stream()
                        .map(key -> key.name().normalized()).collect(Collectors.toSet());
                assertEquals(table.uniqueKeys().size(), uniqueNames.size(),
                        "No duplicated physical UNIQUE name in " + table.qualifiedName());
                for (var fk : table.foreignKeys()) {
                    var target = schema.findTable(fk.referencedTable().name().value()).orElseThrow();
                    boolean referencesKey = target.primaryKey()
                            .map(pk -> pk.columns().equals(fk.referencedColumns())).orElse(false)
                            || target.uniqueKeys().stream()
                                    .anyMatch(uk -> uk.columns().equals(fk.referencedColumns()));
                    assertTrue(referencesKey, "FK must target an existing PK/UK: " + fk.name());
                    for (int i = 0; i < fk.columns().size(); i++) {
                        var local = table.findColumn(fk.columns().get(i).value()).orElseThrow();
                        var remote = target.findColumn(fk.referencedColumns().get(i).value()).orElseThrow();
                        assertEquals(local.dataType(), remote.dataType(),
                                "FK source/target data type mismatch: " + table.qualifiedName()
                                        + "." + fk.name());
                    }
                }
            }
            for (String tableName : List.of("PERSON_EDUCATION_RECORDS", "PERSON_BIRTH_PLACES",
                    "PERSON_LIFE_STATUSES", "PERSON_LEGAL_CAPACITY_DECISIONS")) {
                assertTrue(schema.findTable(tableName).orElseThrow().foreignKeys().stream()
                        .anyMatch(fk -> fk.referencedTable().name().value().equals("PERSONS")
                                && fk.columns().size() == 1
                                && fk.columns().getFirst().value().equals("PARTY_ID")
                                && fk.referencedColumns().getFirst().value().equals("PARTY_ID")));
            }
            assertTrue(schema.findTable("LEGAL_ENTITY_INCORPORATION_REQUESTS").orElseThrow()
                    .foreignKeys().stream().anyMatch(fk ->
                            fk.referencedTable().name().value().equals("ORGANIZATIONS")
                                    && fk.columns().size() == 1
                                    && fk.columns().getFirst().value().equals("PARTY_ID")
                                    && fk.referencedColumns().getFirst().value().equals("PARTY_ID")));
            System.out.println("[EA-CONSTRAINT-COHORT] tables=356 fks=573 uniqueKeys=255"
                    + " duplicateUniqueCollapsed=4 targetMappingsRecovered=5 repeatedEaGuids=18");
        }
    }

    private static DatabaseSchema parseFixture(
            boolean addUnique, boolean mappingToPk, boolean conflictPolicy) {
        String keyOps = addUnique
                ? unique("UQ_PARENT_ALT", false) + unique("UQ_PARENT_1", conflictPolicy)
                : "";
        String targetColumn = mappingToPk ? "ID" : "ALT";
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <XMI xmi.version="1.1" xmlns:UML="omg.org/UML1.3">
                  <XMI.content><UML:Model xmi.id="M" name="EA Model"><UML:Namespace.ownedElement>
                """
                + "<UML:Class name=\"PARENT\" xmi.id=\"PARENT\">"
                + stereotype("table") + "<UML:Classifier.feature>"
                + column("ID") + column("ALT")
                + operation("PK_PARENT", "PK", "ID", "")
                + keyOps
                + "</UML:Classifier.feature></UML:Class>"
                + "<UML:Class name=\"CHILD\" xmi.id=\"CHILD\">"
                + stereotype("table") + "<UML:Classifier.feature>"
                + column("REF_ALT") + operation("FK_CHILD_REF_ALT", "FK", "REF_ALT", "")
                + "</UML:Classifier.feature></UML:Class>"
                + "<UML:Association name=\"(REF_ALT = " + targetColumn + ")\" xmi.id=\"ASSOC\">"
                + stereotype("FK")
                + "<UML:ModelElement.taggedValue>"
                + "<UML:TaggedValue tag=\"ea_sourceName\" value=\"CHILD\"/>"
                + "<UML:TaggedValue tag=\"ea_targetName\" value=\"PARENT\"/>"
                + "<UML:TaggedValue tag=\"styleex\" value=\"FKINFO=SRC=FK_CHILD_REF_ALT:DST=PK_PARENT:;\"/>"
                + "</UML:ModelElement.taggedValue>"
                + "<UML:Association.connection>"
                + "<UML:AssociationEnd name=\"FK_CHILD_REF_ALT\" type=\"CHILD\">"
                + "<UML:ModelElement.taggedValue><UML:TaggedValue tag=\"ea_end\" value=\"source\"/>"
                + "</UML:ModelElement.taggedValue></UML:AssociationEnd>"
                + "<UML:AssociationEnd name=\"PK_PARENT\" type=\"PARENT\">"
                + "<UML:ModelElement.taggedValue><UML:TaggedValue tag=\"ea_end\" value=\"target\"/>"
                + "</UML:ModelElement.taggedValue></UML:AssociationEnd>"
                + "</UML:Association.connection></UML:Association>"
                + "</UML:Namespace.ownedElement></UML:Model></XMI.content></XMI>";
        return new EnterpriseArchitectXmlParser("XCIF").parse("constraint-fixture.xmi",
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "XCIF");
    }

    private static String stereotype(String name) {
        return "<UML:ModelElement.stereotype><UML:Stereotype name=\"" + name
                + "\"/></UML:ModelElement.stereotype>";
    }

    private static String column(String name) {
        return "<UML:Attribute name=\"" + name + "\">" + stereotype("column")
                + "<UML:ModelElement.taggedValue><UML:TaggedValue tag=\"type\" value=\"NUMBER\"/>"
                + "<UML:TaggedValue tag=\"precision\" value=\"9\"/>"
                + "<UML:TaggedValue tag=\"scale\" value=\"0\"/>"
                + "<UML:TaggedValue tag=\"lowerBound\" value=\"1\"/>"
                + "</UML:ModelElement.taggedValue></UML:Attribute>";
    }

    private static String unique(String name, boolean deferrable) {
        return operation(name, "unique", "ALT", deferrable
                ? "<UML:TaggedValue tag=\"deferrable\" value=\"true\"/>" : "");
    }

    private static String operation(String name, String kind, String column, String tags) {
        return "<UML:Operation name=\"" + name + "\">" + stereotype(kind)
                + "<UML:ModelElement.taggedValue>" + tags + "</UML:ModelElement.taggedValue>"
                + "<UML:BehavioralFeature.parameter><UML:Parameter name=\"" + column
                + "\" kind=\"in\"/></UML:BehavioralFeature.parameter></UML:Operation>";
    }
}
