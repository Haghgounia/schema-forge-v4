package com.behsazan.schemaforge.specification.parser.ea;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.util.LinkedHashSet;
import java.util.Set;


/**
 * Read-only inventory of an XMI payload. This is not a logical-to-physical
 * mapping, and must never be used as an authorization to generate DDL.
 */
public final class EaXmiPreflight {
    private EaXmiPreflight() {
    }

    public record Report(
            String contract,
            String modelKind,
            String xmiVersion,
            String exporter,
            String modelName,
            int umlClassCount,
            int umlPropertyCount,
            int umlConstraintCount,
            int umlAssociationCount,
            int physicalTableCount,
            int logicalTableCount,
            int oracleTypeCommentCount,
            int naturalLanguageRuleCount,
            boolean eaExtensionPresent,
            boolean canAttemptDdlGeneration,
            String recommendation) {
        public String failureMessage(String fileName) {
            if ("LOGICAL_UML_NONPHYSICAL".equals(modelKind)) {
                return "EA_LOGICAL_MODEL_NOT_PHYSICAL: File '" + fileName
                        + "' contains " + umlClassCount + " UML classes and "
                        + umlPropertyCount + " owned attributes, but 0 EA physical table stereotypes. "
                        + "It is a logical UML model (" + logicalTableCount
                        + " EA logicalTable stereotypes, " + oracleTypeCommentCount
                        + " OracleType comment hints, " + naturalLanguageRuleCount
                        + " natural-language rules), not an EA physical schema export. "
                        + "Upload a reviewed EA physical XMI with table stereotypes and explicit "
                        + "column/key/FK/check definitions. Inspect this file using POST "
                        + "/api/v1/generate/ea-xml/inspect. No DDL was generated.";
            }
            return "No Enterprise Architect physical table elements found in XML/XMI: "
                    + fileName + "; UML classes=" + umlClassCount
                    + ", properties=" + umlPropertyCount
                    + ". Use POST /api/v1/generate/ea-xml/inspect to inspect the input.";
        }
    }

    /** Builds a metadata-only report from a securely parsed DOM. */
    public static Report fromDocument(Document document, int physicalTableCount) {
        int classes = 0;
        int properties = 0;
        int constraints = 0;
        int associations = 0;
        int oracleComments = 0;
        int naturalRules = 0;
        boolean extension = false;
        String exporter = "";
        String modelName = "";
        Set<String> classIds = new LinkedHashSet<>();
        Set<String> logicalTableIds = new LinkedHashSet<>();
        boolean hasLogicalTypeTags = false;
        NodeList all = document.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            String name = localName(el);
            String xmiType = xmiType(el);
            if (("packagedElement".equals(name) && "uml:Class".equalsIgnoreCase(xmiType))
                    || ("Class".equals(name) && !"ownedEnd".equals(localName(el.getParentNode())))) {
                classes++;
                String classId = xmiAttribute(el, "id");
                if (!classId.isBlank()) {
                    classIds.add(classId);
                    if (isLogicalTableStereotype(el.getAttribute("stereotype"))) {
                        logicalTableIds.add(classId);
                    }
                }
            }
            if ("ownedAttribute".equals(name) || "Attribute".equals(name)) properties++;
            if ("ownedRule".equals(name)) {
                constraints++;
                if (hasNaturalLanguage(el)) naturalRules++;
            }
            if ("packagedElement".equals(name) && "uml:Association".equalsIgnoreCase(xmiType)
                    || "Association".equals(name)) associations++;
            if ("Extension".equals(name)) extension = true;
            if ("ownedComment".equals(name) && el.getTextContent().contains("OracleType=")) {
                oracleComments++;
            }
            if ("Documentation".equals(name)) exporter = firstNonBlank(exporter, el.getAttribute("exporter"));
            if ("XMI.exporter".equals(name)) exporter = firstNonBlank(exporter, el.getTextContent());
            if ("Model".equals(name)) modelName = firstNonBlank(modelName, el.getAttribute("name"));
            if ("tag".equals(name) && "PFM_LogicalType".equalsIgnoreCase(el.getAttribute("name"))) {
                hasLogicalTypeTags = true;
            }
        }
        // The EA extension describes table stereotypes by reference to UML class IDs.
        // Never mistake a logicalTable for the physical EA 'table' stereotype.
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            if (!"element".equals(localName(el))) continue;
            String idRef = xmiAttribute(el, "idref");
            if (!classIds.contains(idRef)) continue;
            for (Node node = el.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element property && "properties".equals(localName(property))
                        && isLogicalTableStereotype(property.getAttribute("stereotype"))) {
                    logicalTableIds.add(idRef);
                }
            }
        }
        int logicalTableCount = logicalTableIds.size();
        String kind = physicalTableCount > 0 ? "EA_PHYSICAL"
                : classes > 0 && (logicalTableCount > 0
                    || (properties > 0 && (oracleComments > 0 || hasLogicalTypeTags)))
                ? "LOGICAL_UML_NONPHYSICAL" : "NO_EA_PHYSICAL_TABLES";
        String recommendation = switch (kind) {
            case "EA_PHYSICAL" -> "Physical EA tables found; generation may still require validation of columns, constraints and references."
                    + (logicalTableCount > 0 ? " Additionally, " + logicalTableCount
                    + " logicalTable classes are excluded from physical DDL generation." : "");
            case "LOGICAL_UML_NONPHYSICAL" -> "Logical UML model (" + logicalTableCount
                    + " EA logicalTable stereotypes), not an approved physical schema. "
                    + "Review and approve physical table stereotypes, types, defaults and executable "
                    + "PK/UK/FK/CHECK constraints in EA before DDL generation. "
                    + "Logical attributes and natural-language rules are not executable SQL.";
            default -> "No EA physical tables were found. Export a physical EA schema XMI with table stereotypes and explicit column metadata.";
        };
        Element root = document.getDocumentElement();
        String version = firstNonBlank(root.getAttribute("xmi:version"),
                root.getAttribute("xmi.version"));
        return new Report("schemaforge-ea-xmi-preflight/v1", kind, version,
                exporter.trim(), modelName, classes, properties, constraints,
                associations, physicalTableCount, logicalTableCount, oracleComments, naturalRules,
                extension, physicalTableCount > 0, recommendation);
    }

    private static String xmiAttribute(Element element, String name) {
        return firstNonBlank(element.getAttributeNS("http://schema.omg.org/spec/XMI/2.1", name),
                element.getAttribute("xmi:" + name));
    }

    private static boolean isLogicalTableStereotype(String raw) {
        if (raw == null || raw.isBlank()) return false;
        // Recognize exact EA stereotype tokens, not partial matches such as 'notLogicalTable'.
        for (String token : raw.replace("<<", "").replace(">>", "").split("[\\s,;]+")) {
            if ("logicalTable".equalsIgnoreCase(token)) return true;
        }
        return false;
    }

    private static boolean hasNaturalLanguage(Element rule) {
        NodeList descendants = rule.getElementsByTagName("*");
        for (int i = 0; i < descendants.getLength(); i++) {
            Element el = (Element) descendants.item(i);
            if ("language".equals(localName(el)) && "natural language".equalsIgnoreCase(
                    el.getTextContent().trim())) return true;
        }
        return false;
    }

    private static String xmiType(Element element) {
        String value = element.getAttributeNS("http://schema.omg.org/spec/XMI/2.1", "type");
        return firstNonBlank(value, element.getAttribute("xmi:type"));
    }

    private static String localName(Node node) {
        if (node == null) return "";
        return node.getLocalName() != null ? node.getLocalName()
                : node.getNodeName().substring(node.getNodeName().lastIndexOf(':') + 1);
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : (second == null ? "" : second);
    }
}
