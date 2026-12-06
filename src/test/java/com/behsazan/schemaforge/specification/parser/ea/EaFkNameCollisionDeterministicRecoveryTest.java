package com.behsazan.schemaforge.specification.parser.ea;

import com.behsazan.schemaforge.generation.issue.SqlIssueCatalog;
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Regression for EA FK operation-name collisions with different source columns. */
class EaFkNameCollisionDeterministicRecoveryTest {

    @Test
    void distinctSourceColumnsRecoverTwoFksWithSameEaOperationName() {
        var schema = parse(false);
        var table = schema.findTable("CHILD").orElseThrow();
        assertEquals(2, table.foreignKeys().size());
        Set<String> names = table.foreignKeys().stream().map(fk -> fk.name().value())
                .collect(Collectors.toSet());
        assertEquals(Set.of("FK_CHILD_KIND_ID", "FK_CHILD_SIZE_ID"), names);
        assertTrue(table.foreignKeys().stream().anyMatch(fk ->
                fk.columns().getFirst().value().equals("KIND_ID")
                        && fk.referencedTable().name().value().equals("PARENT_KIND")
                        && fk.referencedColumns().getFirst().value().equals("KIND_ID")));
        assertTrue(table.foreignKeys().stream().anyMatch(fk ->
                fk.columns().getFirst().value().equals("SIZE_ID")
                        && fk.referencedTable().name().value().equals("PARENT_SIZE")
                        && fk.referencedColumns().getFirst().value().equals("SIZE_ID")));
        String warnings = schema.metadata().get("recovery.warnings");
        assertFalse(warnings.contains("EA_FK_ASSOCIATION_CONFLICT"));
        assertEquals(2, warnings.lines()
                .filter(w -> w.startsWith("EA_FK_SOURCE_NAME_COLLISION_RECOVERED|"))
                .count());
        var issues = SqlIssueCatalog.from(schema, new ValidationReport(true, java.util.List.of())).all();
        assertEquals(2, issues.stream()
                .filter(i -> "EA_FK_SOURCE_NAME_COLLISION_RECOVERED".equals(i.code()))
                .count());
        assertFalse(issues.stream().anyMatch(i -> "EA_FK_ASSOCIATION_CONFLICT".equals(i.code())));
    }

    @Test
    void identicalNameAndSourceColumnsRemainAmbiguousAndFailClosed() {
        var schema = parse(true);
        assertEquals(0, schema.findTable("CHILD").orElseThrow().foreignKeys().size());
        assertTrue(schema.metadata().get("recovery.warnings")
                .contains("EA_FK_ASSOCIATION_STRUCTURAL_MATCH_AMBIGUOUS"));
    }

    @Test
    void customerModelRegressionWhenPathIsProvided() throws Exception {
        String sourcePath = System.getProperty("schemaforge.ea.customer.xmi", "");
        assumeTrue(!sourcePath.isBlank(), "Opt-in with -Dschemaforge.ea.customer.xmi=...");
        try (InputStream in = Files.newInputStream(Path.of(sourcePath))) {
            var schema = new EnterpriseArchitectXmlParser("XCIF").parse("customer.xmi", in, "XCIF");
            assertEquals(356, schema.tables().size(), "Customer v0.6 table inventory changed");
            int fkCount = schema.tables().stream().mapToInt(t -> t.foreignKeys().size()).sum();
            // The original Matched XMI recovered 540 FKs; a later user-fixed XMI
            // can legitimately recover more. Never assume the two files are identical.
            assertTrue(fkCount >= 540, "Customer FK coverage regressed below the accepted 540-FK floor: " + fkCount);
            assertOptionalExpectedCount("schemaforge.ea.expectedFkCount", fkCount);

            String warnings = schema.metadata().getOrDefault("recovery.warnings", "");
            long conflicts = warnings.lines()
                    .filter(w -> w.startsWith("EA_FK_ASSOCIATION_CONFLICT|"))
                    .count();
            long recovered = warnings.lines()
                    .filter(w -> w.startsWith("EA_FK_SOURCE_NAME_COLLISION_RECOVERED|"))
                    .count();
            long structuralAmbiguities = warnings.lines()
                    .filter(w -> w.startsWith("EA_FK_ASSOCIATION_STRUCTURAL_MATCH_AMBIGUOUS|"))
                    .count();
            assertEquals(0L, conflicts, "Unresolved EA FK association-name collisions");
            assertEquals(0L, structuralAmbiguities, "Ambiguous EA FK structural bindings");
            assertOptionalExpectedCount("schemaforge.ea.expectedRecoveredCount", recovered);

            // Validate the actual reference graph, not only a fixed FK total.
            for (var table : schema.tables()) {
                Set<String> names = table.foreignKeys().stream()
                        .map(fk -> fk.name().normalized()).collect(Collectors.toSet());
                assertEquals(table.foreignKeys().size(), names.size(),
                        "Duplicate FK physical names in " + table.qualifiedName());
                for (var fk : table.foreignKeys()) {
                    var referenced = schema.findTable(fk.referencedTable().name().value());
                    assertTrue(referenced.isPresent(), "Missing FK target table "
                            + table.qualifiedName() + "." + fk.name());
                    var target = referenced.orElseThrow();
                    for (var column : fk.referencedColumns()) {
                        assertTrue(target.findColumn(column.value()).isPresent(),
                                "Missing FK target column " + target.qualifiedName() + "." + column);
                    }
                    boolean pointsToKey = target.primaryKey()
                            .map(key -> key.columns().equals(fk.referencedColumns()))
                            .orElse(false)
                            || target.uniqueKeys().stream()
                                    .anyMatch(key -> key.columns().equals(fk.referencedColumns()));
                    assertTrue(pointsToKey, "FK must reference a PK or UK: "
                            + table.qualifiedName() + "." + fk.name());
                }
            }
            System.out.printf("[EA-FK-COHORT] tables=%d, foreignKeys=%d, "
                            + "recoveredNameCollisions=%d, unresolvedConflicts=%d, "
                            + "structuralAmbiguities=%d%n",
                    schema.tables().size(), fkCount, recovered, conflicts, structuralAmbiguities);
        }
    }

    private static void assertOptionalExpectedCount(String propertyName, long actual) {
        String configured = System.getProperty(propertyName, "").trim();
        if (!configured.isBlank()) {
            long expected = Long.parseLong(configured);
            assertEquals(expected, actual, "Configured acceptance count for " + propertyName);
        }
    }

    private static com.behsazan.schemaforge.domain.model.DatabaseSchema parse(boolean sameSourceColumns) {
        String secondColumn = sameSourceColumns ? "KIND_ID" : "SIZE_ID";
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <XMI xmi.version="1.1" xmlns:UML="omg.org/UML1.3">
                  <XMI.content><UML:Model name="EA Model" xmi.id="MODEL"><UML:Namespace.ownedElement>
                """
                + table("PARENT_KIND", "KIND_ID", "")
                + table("PARENT_SIZE", "SIZE_ID", "")
                + table("CHILD", "KIND_ID", "SIZE_ID")
                + "<UML:Operation name=\"FK_CHILD_ORGANIZATIO\"><UML:ModelElement.stereotype>"
                + "<UML:Stereotype name=\"FK\"/></UML:ModelElement.stereotype>"
                + "<UML:BehavioralFeature.parameter><UML:Parameter name=\"KIND_ID\" kind=\"in\"/>"
                + "</UML:BehavioralFeature.parameter></UML:Operation>"
                + "<UML:Operation name=\"FK_CHILD_ORGANIZATIO\"><UML:ModelElement.stereotype>"
                + "<UML:Stereotype name=\"FK\"/></UML:ModelElement.stereotype>"
                + "<UML:BehavioralFeature.parameter><UML:Parameter name=\"" + secondColumn + "\" kind=\"in\"/>"
                + "</UML:BehavioralFeature.parameter></UML:Operation>"
                + "</UML:Classifier.feature></UML:Class>"
                + association("KIND_ASSOC", "KIND_ID", "PARENT_KIND", "KIND_ID")
                + association("SIZE_ASSOC", "SIZE_ID", "PARENT_SIZE", "SIZE_ID")
                + "</UML:Namespace.ownedElement></UML:Model></XMI.content></XMI>";
        return new EnterpriseArchitectXmlParser("XCIF").parse("fk-collision.xml",
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "XCIF");
    }

    private static String table(String name, String col1, String col2) {
        StringBuilder xml = new StringBuilder("<UML:Class name=\"" + name + "\" xmi.id=\"" + name + "\">"
                + "<UML:ModelElement.stereotype><UML:Stereotype name=\"table\"/>"
                + "</UML:ModelElement.stereotype><UML:Classifier.feature>");
        for (String col : new String[]{col1, col2}) {
            if (col.isBlank()) continue;
            xml.append("<UML:Attribute name=\"").append(col).append("\">"
                    + "<UML:ModelElement.stereotype><UML:Stereotype name=\"column\"/>"
                    + "</UML:ModelElement.stereotype><UML:ModelElement.taggedValue>"
                    + "<UML:TaggedValue tag=\"type\" value=\"NUMBER\"/>"
                    + "<UML:TaggedValue tag=\"precision\" value=\"9\"/>"
                    + "<UML:TaggedValue tag=\"scale\" value=\"0\"/>"
                    + "<UML:TaggedValue tag=\"lowerBound\" value=\"1\"/>"
                    + "</UML:ModelElement.taggedValue></UML:Attribute>");
        }
        if (!name.equals("CHILD")) {
            xml.append("<UML:Operation name=\"PK_").append(name).append("\">"
                    + "<UML:ModelElement.stereotype><UML:Stereotype name=\"PK\"/>"
                    + "</UML:ModelElement.stereotype><UML:BehavioralFeature.parameter>"
                    + "<UML:Parameter name=\"").append(col1).append("\" kind=\"in\"/>"
                    + "</UML:BehavioralFeature.parameter></UML:Operation>"
                    + "</UML:Classifier.feature></UML:Class>");
        }
        return xml.toString();
    }

    private static String association(String id, String srcCol, String target, String targetCol) {
        return "<UML:Association xmi.id=\"" + id + "\" name=\"(" + srcCol + " = " + targetCol + ")\">"
                + "<UML:ModelElement.stereotype><UML:Stereotype name=\"FK\"/>"
                + "</UML:ModelElement.stereotype><UML:ModelElement.taggedValue>"
                + "<UML:TaggedValue tag=\"ea_sourceName\" value=\"CHILD\"/>"
                + "<UML:TaggedValue tag=\"ea_targetName\" value=\"" + target + "\"/>"
                + "<UML:TaggedValue tag=\"styleex\" value=\"FKINFO=SRC=FK_CHILD_ORGANIZATIO:DST=PK_"
                + target + ":;\"/></UML:ModelElement.taggedValue>"
                + "<UML:Association.connection>"
                + "<UML:AssociationEnd name=\"FK_CHILD_ORGANIZATIO\" type=\"CHILD\">"
                + "<UML:ModelElement.taggedValue><UML:TaggedValue tag=\"ea_end\" value=\"source\"/>"
                + "</UML:ModelElement.taggedValue></UML:AssociationEnd>"
                + "<UML:AssociationEnd name=\"PK_" + target + "\" type=\"" + target + "\">"
                + "<UML:ModelElement.taggedValue><UML:TaggedValue tag=\"ea_end\" value=\"target\"/>"
                + "</UML:ModelElement.taggedValue></UML:AssociationEnd>"
                + "</UML:Association.connection></UML:Association>";
    }
}
