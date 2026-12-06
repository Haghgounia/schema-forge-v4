package com.behsazan.schemaforge.specification.parser.ea;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Prevents accidental logical UML -> physical DDL conversion. */
class EaXmiPreflightRegressionTest {
    private static final String LOGICAL = """
            <?xml version="1.0" encoding="UTF-8"?>
            <xmi:XMI xmlns:xmi="http://schema.omg.org/spec/XMI/2.1"
                     xmlns:uml="http://schema.omg.org/spec/UML/2.1" xmi:version="2.1">
              <xmi:Documentation exporter="Bank Mellat Logical Model Catalog"/>
              <uml:Model xmi:id="M" name="BANK_MELLAT_CUSTOMER_LOGICAL_MODEL">
                <packagedElement xmi:type="uml:Class" xmi:id="T" name="PARTIES">
                  <ownedAttribute xmi:type="uml:Property" name="PARTY_ID" xmi:id="A">
                    <ownedComment><body>OracleType=NUMBER(9)\nPrimaryKey=True</body></ownedComment>
                  </ownedAttribute>
                  <ownedRule xmi:type="uml:Constraint" name="IDENTITY_PARTIES">
                    <specification xmi:type="uml:OpaqueExpression">
                      <language>Natural language</language>
                      <body>Generated ALWAYS numeric identity, logical metadata only.</body>
                    </specification>
                  </ownedRule>
                </packagedElement>
              </uml:Model>
            </xmi:XMI>
            """;
    private static final String PHYSICAL = """
            <?xml version="1.0" encoding="UTF-8"?>
            <xmi:XMI xmlns:xmi="http://schema.omg.org/spec/XMI/2.1"
                     xmlns:uml="http://schema.omg.org/spec/UML/2.1" xmi:version="2.1">
              <uml:Model xmi:id="M" name="IAM">
                <packagedElement xmi:type="uml:Class" xmi:id="T" name="REF_DOMAIN_TYPES">
                  <ownedAttribute xmi:type="uml:Property" xmi:id="C" name="DOMAIN_TYPE_CODE"/>
                </packagedElement>
              </uml:Model>
              <xmi:Extension extender="Enterprise Architect">
                <elements>
                  <element xmi:idref="T" name="REF_DOMAIN_TYPES"><properties stereotype="table"/></element>
                  <attribute xmi:idref="C" name="DOMAIN_TYPE_CODE"><properties type="VARCHAR2(40 CHAR)"/></attribute>
                </elements>
              </xmi:Extension>
            </xmi:XMI>
            """;

    private static ByteArrayInputStream stream(String xml) {
        return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void classifiesLogicalModelAndBlocksDdlFailClosed() {
        var parser = new EnterpriseArchitectXmlParser();
        var report = parser.inspect(stream(LOGICAL));
        assertEquals("LOGICAL_UML_NONPHYSICAL", report.modelKind());
        assertEquals(1, report.umlClassCount());
        assertEquals(1, report.umlPropertyCount());
        assertEquals(1, report.umlConstraintCount());
        assertEquals(1, report.naturalLanguageRuleCount());
        assertEquals(0, report.physicalTableCount());
        assertEquals(1, report.oracleTypeCommentCount());
        assertFalse(report.canAttemptDdlGeneration());
        var failure = assertThrows(IllegalArgumentException.class,
                () -> parser.parse("logical.xmi", stream(LOGICAL)));
        assertTrue(failure.getMessage().contains("EA_LOGICAL_MODEL_NOT_PHYSICAL"));
        assertTrue(failure.getMessage().contains("No DDL was generated"));
    }

    @Test
    void recognizesPfmLogicalTableStereotypesWithoutOracleTypeComments() {
        String pfm = """
                <?xml version="1.0" encoding="UTF-8"?>
                <xmi:XMI xmlns:xmi="http://schema.omg.org/spec/XMI/2.1"
                         xmlns:uml="http://schema.omg.org/spec/UML/2.1" xmi:version="2.1">
                  <uml:Model xmi:id="M" name="PFM">
                    <packagedElement xmi:type="uml:Class" xmi:id="T" name="SUBJECTS">
                      <ownedAttribute xmi:type="uml:Property" xmi:id="C" name="SUBJECT_ID"/>
                    </packagedElement>
                  </uml:Model>
                  <xmi:Extension extender="Enterprise Architect">
                    <elements>
                      <element xmi:idref="T" name="SUBJECTS">
                        <properties stereotype="logicalTable"/>
                        <attributes><attribute xmi:idref="C">
                          <tags><tag name="PFM_LogicalType" value="UUID"/></tags>
                        </attribute></attributes>
                      </element>
                    </elements>
                  </xmi:Extension>
                </xmi:XMI>
                """;
        var parser = new EnterpriseArchitectXmlParser();
        var report = parser.inspect(stream(pfm));
        assertEquals("LOGICAL_UML_NONPHYSICAL", report.modelKind());
        assertEquals(1, report.umlClassCount());
        assertEquals(1, report.logicalTableCount());
        assertEquals(0, report.physicalTableCount());
        assertEquals(0, report.oracleTypeCommentCount());
        assertFalse(report.canAttemptDdlGeneration());
        assertTrue(report.recommendation().contains("logicalTable"));
        var failure = assertThrows(IllegalArgumentException.class,
                () -> parser.parse("PFM-EA-XMI-2.1.xml", stream(pfm)));
        assertTrue(failure.getMessage().contains("EA_LOGICAL_MODEL_NOT_PHYSICAL"));
    }

    @Test
    void distinguishesUnclassifiedUmlFromExplicitLogicalTable() {
        String generic = """
                <xmi:XMI xmlns:xmi="http://schema.omg.org/spec/XMI/2.1"
                         xmlns:uml="http://schema.omg.org/spec/UML/2.1" xmi:version="2.1">
                  <uml:Model xmi:id="M" name="Generic">
                    <packagedElement xmi:type="uml:Class" xmi:id="C" name="Example">
                      <ownedAttribute xmi:type="uml:Property" name="ID"/>
                    </packagedElement>
                  </uml:Model>
                </xmi:XMI>
                """;
        var report = new EnterpriseArchitectXmlParser().inspect(stream(generic));
        assertEquals("NO_EA_PHYSICAL_TABLES", report.modelKind());
        assertEquals(0, report.logicalTableCount());
        assertFalse(report.canAttemptDdlGeneration());
    }

    @Test
    void doesNotPromoteLogicalTableInMixedPhysicalAndLogicalEaModel() {
        String mixed = """
                <xmi:XMI xmlns:xmi="http://schema.omg.org/spec/XMI/2.1"
                         xmlns:uml="http://schema.omg.org/spec/UML/2.1" xmi:version="2.1">
                  <uml:Model xmi:id="M" name="Mixed">
                    <packagedElement xmi:type="uml:Class" xmi:id="P" name="PHYSICAL"/>
                    <packagedElement xmi:type="uml:Class" xmi:id="L" name="LOGICAL"/>
                  </uml:Model>
                  <xmi:Extension extender="Enterprise Architect">
                    <elements>
                      <element xmi:idref="P"><properties stereotype="table"/></element>
                      <element xmi:idref="L"><properties stereotype="logicalTable"/></element>
                    </elements>
                  </xmi:Extension>
                </xmi:XMI>
                """;
        var report = new EnterpriseArchitectXmlParser().inspect(stream(mixed));
        assertEquals("EA_PHYSICAL", report.modelKind());
        assertEquals(1, report.physicalTableCount());
        assertEquals(1, report.logicalTableCount());
        assertTrue(report.canAttemptDdlGeneration());
        assertTrue(report.recommendation().contains("excluded"));
    }

    @Test
    void detectsExtensionBackedPhysicalTablesWithoutPromotingLogicalProperties() {
        var report = new EnterpriseArchitectXmlParser().inspect(stream(PHYSICAL));
        assertEquals("EA_PHYSICAL", report.modelKind());
        assertEquals(1, report.physicalTableCount());
        assertEquals(0, report.logicalTableCount());
        assertTrue(report.eaExtensionPresent());
        assertTrue(report.canAttemptDdlGeneration());
    }

    @Test
    void rejectsDtdToAvoidExternalEntityExpansion() {
        var parser = new EnterpriseArchitectXmlParser();
        String payload = "<!DOCTYPE a [ <!ENTITY ext SYSTEM 'file:///etc/passwd'> ]>"
                + "<a>&ext;</a>";
        assertThrows(IllegalArgumentException.class, () -> parser.inspect(stream(payload)));
    }

    /** Optional real corpus test, never needed during a normal clean test. */
    @Test
    @EnabledIfSystemProperty(named = "schemaforge.customer.logical.file", matches = ".+")
    void classifiesRealCustomerLogicalModel() throws Exception {
        Path file = Path.of(System.getProperty("schemaforge.customer.logical.file"));
        try (var input = Files.newInputStream(file)) {
            var report = new EnterpriseArchitectXmlParser().inspect(input);
            assertEquals("LOGICAL_UML_NONPHYSICAL", report.modelKind());
            assertEquals(356, report.umlClassCount());
            assertEquals(2418, report.umlPropertyCount());
            assertEquals(623, report.umlConstraintCount());
            assertEquals(573, report.umlAssociationCount());
            assertEquals(0, report.physicalTableCount());
            assertFalse(report.canAttemptDdlGeneration());
        }
    }
}
