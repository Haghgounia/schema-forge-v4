package com.behsazan.schemaforge.specification.parser.ea;

import com.behsazan.schemaforge.domain.enums.IndexType;
import com.behsazan.schemaforge.domain.enums.ReferentialAction;
import com.behsazan.schemaforge.domain.enums.SortDirection;
import com.behsazan.schemaforge.domain.model.CheckConstraint;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.ForeignKey;
import com.behsazan.schemaforge.domain.model.Index;
import com.behsazan.schemaforge.domain.model.IndexColumn;
import com.behsazan.schemaforge.domain.model.PrimaryKey;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.model.UniqueKey;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.DefaultValue;
import com.behsazan.schemaforge.domain.valueobject.Description;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.domain.valueobject.LengthSemantics;
import com.behsazan.schemaforge.domain.valueobject.QualifiedName;
import com.behsazan.schemaforge.specification.normalization.SpecificationNormalizer;
import com.behsazan.schemaforge.performance.EaPerformanceDiagnostics;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Enterprise Architect XMI 1.x / 2.1 importer.
 *
 * <p>The importer is an input adapter only: it converts EA table/column/key/index
 * elements to the existing DBMS-neutral SchemaForge model. DDL and comparison
 * workbooks continue to use the normal Oracle/PostgreSQL pipeline.</p>
 */
public final class EnterpriseArchitectXmlParser {
    private static final Pattern FK_INFO = Pattern.compile(
            "(?i)FKINFO\\s*=\\s*SRC=([^:;]+):DST=([^:;]+):");
    private static final Pattern COLUMN_PAIR = Pattern.compile(
            "([A-Za-z][A-Za-z0-9_$#]*)\\s*=\\s*([A-Za-z][A-Za-z0-9_$#]*)");
    private static final Pattern CHECK_WRAPPER = Pattern.compile(
            "(?is)^CHECK\\s*\\((.*)\\)\\s*;?$");
    // Explicit Oracle SQL CHECK function; never infer arbitrary prose as executable SQL.
    private static final Pattern ORACLE_REGEXP_LIKE_CHECK = Pattern.compile(
            "(?is)^REGEXP_LIKE\\s*\\(\\s*[A-Z][A-Z0-9_$#]*\\s*,\\s*'(?:''|[^'])*'"
                    + "(?:\\s*,\\s*'(?:''|[^'])*')?\\s*\\)$");
    // Restricted EA prose grammar. Never interpret arbitrary natural-language CHECK rules.
    private static final Pattern EA_CHECK_IFF_LITERAL_NULL = Pattern.compile(
            "(?i)^([A-Z][A-Z0-9_$#]*)\\s*=\\s*('(?:''|[^'])*')\\s+iff\\s+([A-Z][A-Z0-9_$#]*)\\s+IS\\s+NULL$");
    private static final Pattern EA_CHECK_IFF_NULL_NULL = Pattern.compile(
            "(?i)^([A-Z][A-Z0-9_$#]*)\\s+IS\\s+NULL\\s+iff\\s+([A-Z][A-Z0-9_$#]*)\\s+IS\\s+NULL$");
    private static final Pattern EA_CHECK_BOTH_NULL_OR_POPULATED = Pattern.compile(
            "(?i)^([A-Z][A-Z0-9_$#]*)\\s+and\\s+([A-Z][A-Z0-9_$#]*)\\s+must\\s+be\\s+both\\s+null\\s+or\\s+both\\s+populated$");
    private static final Pattern UML21_SEQUENCE_NEXTVAL = Pattern.compile(
            "(?i)^[A-Z][A-Z0-9_$#]*(?:\\.[A-Z][A-Z0-9_$#]*)?\\.NEXTVAL$");
    private static final Pattern UML21_RULE_PREFIX = Pattern.compile(
            "(?is)^\\s*(PK|FK|UQ|UK|CK|CHECK)\\s*:\\s*(.+)$");
    private static final Pattern UML21_KEY_COLUMNS = Pattern.compile(
            "(?is)^(?:PRIMARY\\s+KEY|UNIQUE)\\s*\\(([^()]*)\\)$");
    private static final Pattern UML21_FOREIGN_KEY = Pattern.compile(
            "(?is)^FOREIGN\\s+KEY\\s*\\(([^()]*)\\)\\s+REFERENCES\\s+"
                    + "(?:[A-Z][A-Z0-9_$#]*\\.)?([A-Z][A-Z0-9_$#]*)\\s*\\(([^()]*)\\)$");
    private static final Pattern UML21_CONNECTOR_ENDPOINT = Pattern.compile(
            "(?is)^\\s*(?:[A-Z][A-Z0-9_$#]*\\.)?([A-Z][A-Z0-9_$#]*)\\."
                    + "([A-Z][A-Z0-9_$#,\\s]*)\\s*$");
    private static final String DEFAULT_SCHEMA = "COL";
    private static final Set<String> SCHEMA_TAGS = Set.of(
            "SCHEMA", "SCHEMA_NAME", "SCHEMANAME", "OWNER", "DATABASE_OWNER",
            "DATABASE_SCHEMA", "DB_SCHEMA", "DBSCHEMA");

    private final String configuredDefaultSchema;
    private final boolean primaryKeyAsIdentity;

    public EnterpriseArchitectXmlParser() {
        this(DEFAULT_SCHEMA, false);
    }

    public EnterpriseArchitectXmlParser(String configuredDefaultSchema) {
        this(configuredDefaultSchema, false);
    }

    public EnterpriseArchitectXmlParser(String configuredDefaultSchema, boolean primaryKeyAsIdentity) {
        this.configuredDefaultSchema = sanitizeIdentifier(
                firstNonBlank(configuredDefaultSchema, DEFAULT_SCHEMA), DEFAULT_SCHEMA);
        this.primaryKeyAsIdentity = primaryKeyAsIdentity;
    }

    public DatabaseSchema parse(String fileName, InputStream inputStream) {
        return parse(fileName, inputStream, null);
    }

    public DatabaseSchema parse(String fileName, InputStream inputStream, String schemaOverride) {
        Objects.requireNonNull(fileName, "fileName must not be null");
        Objects.requireNonNull(inputStream, "inputStream must not be null");
        try {
            long start = System.nanoTime();
            Document document = secureFactory().newDocumentBuilder().parse(inputStream);
            long xmlLoaded = System.nanoTime();
            document.getDocumentElement().normalize();
            long domNormalized = System.nanoTime();

            EaExtensionIndex extensionIndex = EaExtensionIndex.from(document);
            long extensionsIndexed = System.nanoTime();
            List<Element> tableElements = findTableClasses(document, extensionIndex);
            long tablesDiscovered = System.nanoTime();
            if (tableElements.isEmpty()) {
                throw new IllegalArgumentException(
                        EaXmiPreflight.fromDocument(document, 0).failureMessage(fileName));
            }

            String requestedSchema = schemaOverride == null || schemaOverride.isBlank()
                    ? ""
                    : sanitizeIdentifier(schemaOverride, configuredDefaultSchema);
            String globalXmlSchema = findExplicitSchema(document.getDocumentElement(), extensionIndex);
            if (globalXmlSchema.isBlank()) {
                globalXmlSchema = tableElements.stream()
                        .map(element -> findExplicitSchema(element, extensionIndex))
                        .filter(value -> !value.isBlank())
                        .findFirst().orElse("");
            }
            String schemaName = sanitizeIdentifier(
                    firstNonBlank(requestedSchema, globalXmlSchema, configuredDefaultSchema),
                    configuredDefaultSchema);
            boolean forceRequestedSchema = !requestedSchema.isBlank();

            List<String> warnings = new ArrayList<>();
            Map<String, EaTable> tablesById = new LinkedHashMap<>();
            Map<String, EaTable> logicalTablesByQualifiedName = new LinkedHashMap<>();
            Map<String, Integer> tableElementCountsByQualifiedName = new LinkedHashMap<>();
            for (Element tableElement : tableElements) {
                EaTable table = parseTableDefinition(
                        tableElement, schemaName, forceRequestedSchema, extensionIndex, warnings);
                tablesById.put(table.xmiId(), table);
                String logicalTableKey = logicalTableKey(table);
                logicalTablesByQualifiedName.putIfAbsent(logicalTableKey, table);
                tableElementCountsByQualifiedName.merge(logicalTableKey, 1, Integer::sum);
            }

            long tablesDecoded = System.nanoTime();
            List<EaAssociation> associations = parseAssociations(
                    document, tablesById, extensionIndex);
            Map<String, EaAssociation> associationBySourceOperation = indexAssociations(
                    tablesById, associations, warnings);
            long associationsResolved = System.nanoTime();
            DatabaseSchema.Builder schema = DatabaseSchema.builder(schemaName)
                    .metadata("source.fileName", fileName)
                    .metadata("source.format", "EA-XMI")
                    .metadata("source.eaExporter", exporter(document))
                    .metadata("source.eaExporterVersion", exporterVersion(document))
                    .metadata("source.eaXmiDialect", xmiDialect(document))
                    .metadata("source.eaDefaultSchema", configuredDefaultSchema)
                    .metadata("source.eaRequestedSchema", requestedSchema)
                    .metadata("source.eaPrimaryKeyIdentityPolicy", primaryKeyAsIdentity
                            ? "PK_INFERENCE_COMPATIBILITY"
                            : "EXPLICIT_ONLY")
                    .metadata("source.eaSchemaResolution", forceRequestedSchema
                            ? "API_PARAMETER"
                            : (globalXmlSchema.isBlank() ? "CONFIG_DEFAULT" : "XML"));

            for (EaTable eaTable : logicalTablesByQualifiedName.values()) {
                Table builtTable = buildTable(
                        eaTable, tablesById, associationBySourceOperation, warnings,
                        primaryKeyAsIdentity);
                validateUml21RuleCompleteness(eaTable, builtTable);
                schema.addTable(builtTable);
            }
            if (!warnings.isEmpty()) {
                schema.metadata("recovery.warningCount", Integer.toString(warnings.size()));
                schema.metadata("recovery.warnings", String.join(System.lineSeparator(), warnings));
            }
            int duplicateTableElementCount = tableElementCountsByQualifiedName.values().stream()
                    .filter(count -> count > 1)
                    .mapToInt(count -> count - 1)
                    .sum();
            String duplicateTables = tableElementCountsByQualifiedName.entrySet().stream()
                    .filter(entry -> entry.getValue() > 1)
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .collect(java.util.stream.Collectors.joining(","));

            schema.metadata("source.eaTableElementCount", Integer.toString(tableElements.size()));
            schema.metadata("source.eaTableCount", Integer.toString(logicalTablesByQualifiedName.size()));
            schema.metadata("source.eaDuplicateTableCount", Integer.toString(
                    (int) tableElementCountsByQualifiedName.values().stream()
                            .filter(count -> count > 1)
                            .count()));
            schema.metadata("source.eaDuplicateTableElementCount",
                    Integer.toString(duplicateTableElementCount));
            if (!duplicateTables.isBlank()) {
                schema.metadata("source.eaDuplicateTables", duplicateTables);
            }
            DatabaseSchema built = schema.build();
            long modelBuilt = System.nanoTime();
            DatabaseSchema normalized = new SpecificationNormalizer().normalize(built);
            long finished = System.nanoTime();
            if (EaPerformanceDiagnostics.enabled()) {
                EaPerformanceDiagnostics.log("parse", "file=" + EaPerformanceDiagnostics.safeLabel(fileName)
                        + " xml_ms=" + EaPerformanceDiagnostics.millis(xmlLoaded - start)
                        + " dom_normalize_ms=" + EaPerformanceDiagnostics.millis(domNormalized - xmlLoaded)
                        + " extension_index_ms=" + EaPerformanceDiagnostics.millis(extensionsIndexed - domNormalized)
                        + " table_discovery_ms=" + EaPerformanceDiagnostics.millis(tablesDiscovered - extensionsIndexed)
                        + " table_decode_ms=" + EaPerformanceDiagnostics.millis(tablesDecoded - tablesDiscovered)
                        + " association_ms=" + EaPerformanceDiagnostics.millis(associationsResolved - tablesDecoded)
                        + " model_build_ms=" + EaPerformanceDiagnostics.millis(modelBuilt - associationsResolved)
                        + " canonical_normalize_ms=" + EaPerformanceDiagnostics.millis(finished - modelBuilt)
                        + " total_ms=" + EaPerformanceDiagnostics.millis(finished - start)
                        + " tables=" + normalized.tables().size()
                        + " columns=" + normalized.tables().stream().mapToInt(t -> t.columns().size()).sum());
            }
            return normalized;
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("Unable to parse EA XML/XMI: " + fileName, exception);
        }
    }

    /** Inspects both logical and physical XMI without generating DDL or contacting any DBMS. */
    public EaXmiPreflight.Report inspect(InputStream inputStream) {
        Objects.requireNonNull(inputStream, "inputStream must not be null");
        try {
            Document document = secureFactory().newDocumentBuilder().parse(inputStream);
            document.getDocumentElement().normalize();
            EaExtensionIndex extensions = EaExtensionIndex.from(document);
            int physicalTables = findTableClasses(document, extensions).size();
            return EaXmiPreflight.fromDocument(document, physicalTables);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Unable to inspect EA XML/XMI input", exception);
        }
    }

    private static DocumentBuilderFactory secureFactory() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory;
    }

    private EaTable parseTableDefinition(
            Element tableElement, String defaultSchema, boolean forceDefaultSchema,
            EaExtensionIndex extensionIndex, List<String> warnings) {
        Map<String, String> tableTags = taggedValues(tableElement, extensionIndex);
        String tableName = sanitizeIdentifier(attribute(tableElement, "name"), "UNNAMED_TABLE");
        String tableSchema = forceDefaultSchema
                ? defaultSchema
                : sanitizeIdentifier(
                        firstNonBlank(schemaFromTags(tableTags),
                                findExplicitSchema(parentElement(tableElement), extensionIndex), defaultSchema),
                        defaultSchema);
        String persianName = normalizeDocumentation(tag(tableTags, "alias"));
        String description = normalizeDocumentation(firstNonBlank(
                tag(tableTags, "documentation"),
                tag(tableTags, "notes"),
                tag(tableTags, "description"),
                // Backward compatibility for older EA exports that used Alias as the only table text.
                tag(tableTags, "alias")));

        List<EaColumn> columns = new ArrayList<>();
        int fallbackPosition = 0;
        for (Element attribute : classifierMembers(
                tableElement, "Attribute", "ownedAttribute", "Property")) {
            if (!isStereotype(attribute, "column", extensionIndex)
                    && !isUml21PhysicalColumn(attribute, extensionIndex)) continue;
            if (isEaCheckPseudoColumn(attribute, extensionIndex)) {
                warnings.add("EA_CHECK_PSEUDO_COLUMN_IGNORED|table=" + tableName
                        + "|attribute=" + sanitizeIdentifier(attribute(attribute, "name"), "UNNAMED_CHECK")
                        + "|type=CHECK");
                continue;
            }
            columns.add(parseColumn(attribute, fallbackPosition++, extensionIndex));
        }
        columns.sort(Comparator.comparingInt(EaColumn::position));
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("EA table " + tableName + " does not contain any column elements");
        }

        List<EaOperation> operations = new ArrayList<>();
        for (Element operation : classifierMembers(
                tableElement, "Operation", "ownedOperation", "Operation")) {
            operations.add(parseOperation(operation, extensionIndex));
        }
        // UML 2.1 exports can encode physical PK/FK/UK/CHECK constraints as
        // ownedRule rather than EA operation stereotypes. Read the explicit SQL
        // expression, never infer a constraint solely from its name.
        for (Element rule : childElements(tableElement)) {
            if ("ownedRule".equals(localName(rule)) && isXmiType(rule, "Constraint")) {
                operations.add(parseUml21Rule(rule, columns, tableName));
            }
        }

        return new EaTable(
                firstNonBlank(xmiId(tableElement), tableName),
                tableSchema,
                tableName,
                persianName,
                description,
                List.copyOf(columns),
                List.copyOf(operations));
    }

    /** A core UML Property is a physical column only with EA extension type evidence. */
    private static boolean isUml21PhysicalColumn(
            Element attribute, EaExtensionIndex extensionIndex) {
        if (!"ownedAttribute".equals(localName(attribute)) || !isXmiType(attribute, "Property")) {
            return false;
        }
        Element extension = extensionIndex.nodeFor(attribute);
        if (extension == null || !"attribute".equals(localName(extension))) return false;
        String physicalType = attribute(directChild(extension, "properties"), "type");
        if (physicalType.isBlank()) {
            throw new IllegalArgumentException("EA XMI 2.1 physical column missing type: "
                    + attribute(attribute, "name"));
        }
        return true;
    }

    /** Parse the explicit SQL-backed ownedRule dialect; unsupported rules fail closed. */
    private static EaOperation parseUml21Rule(
            Element rule, List<EaColumn> columns, String tableName) {
        String name = sanitizeIdentifier(attribute(rule, "name"), "");
        Element specification = directChild(rule, "specification");
        Element body = directChild(specification, "body");
        String expression = body == null ? "" : body.getTextContent().trim();
        Matcher prefix = UML21_RULE_PREFIX.matcher(expression);
        if (name.isBlank() || !prefix.matches()) {
            throw new IllegalArgumentException("EA XMI 2.1 rule lacks a recognized definition: table="
                    + tableName + ", rule=" + name);
        }
        String prefixKind = prefix.group(1).toUpperCase(Locale.ROOT);
        String detail = prefix.group(2).trim();
        String stereotype = switch (prefixKind) {
            case "PK" -> "PK";
            case "FK" -> "FK";
            case "UQ", "UK" -> "UK";
            case "CK", "CHECK" -> "CHECK";
            default -> throw new IllegalArgumentException("Unsupported EA rule: " + name);
        };
        if (!(name.toUpperCase(Locale.ROOT).startsWith(prefixKind + "_")
                || ("CHECK".equals(prefixKind) && name.startsWith("CK_")))) {
            throw new IllegalArgumentException("EA XMI 2.1 rule name/body kind mismatch: " + name);
        }
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("PORTABLE_RULE", "true");
        if ("CHECK".equals(stereotype)) {
            String check = normalizeCheckExpression(detail);
            if (check.isBlank() || !looksLikeCheckExpression(check)) {
                throw new IllegalArgumentException("EA XMI 2.1 CHECK expression unresolved: " + name);
            }
            tags.put("EXPRESSION", check);
            return new EaOperation(name, stereotype, List.of(), Map.copyOf(tags));
        }
        String columnList = detail;
        if ("FK".equals(stereotype) && detail.toUpperCase(Locale.ROOT).startsWith("FOREIGN")) {
            Matcher foreignKey = UML21_FOREIGN_KEY.matcher(detail);
            if (!foreignKey.matches()) {
                throw new IllegalArgumentException("EA XMI 2.1 FK expression unresolved: " + name);
            }
            columnList = foreignKey.group(1);
            tags.put("PORTABLETARGETTABLE", sanitizeIdentifier(foreignKey.group(2), ""));
            tags.put("PORTABLEREFERENCEDCOLUMNS", String.join(",",
                    parseUml21Columns(foreignKey.group(3), name)));
        } else if (!"FK".equals(stereotype) && detail.contains("(")) {
            Matcher key = UML21_KEY_COLUMNS.matcher(detail);
            if (!key.matches()) {
                throw new IllegalArgumentException("EA XMI 2.1 key expression unresolved: " + name);
            }
            columnList = key.group(1);
        }
        List<String> names = parseUml21Columns(columnList, name);
        List<EaParameter> parameters = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            if (!columnExists(columns, names.get(i))) {
                throw new IllegalArgumentException("EA XMI 2.1 rule refers to missing column: "
                        + tableName + "." + names.get(i) + " (" + name + ")");
            }
            parameters.add(new EaParameter(names.get(i), i, SortDirection.ASC));
        }
        return new EaOperation(name, stereotype, List.copyOf(parameters), Map.copyOf(tags));
    }

    private static List<String> parseUml21Columns(String columns, String constraintName) {
        List<String> names = new ArrayList<>();
        for (String part : columns.split(",", -1)) {
            String trimmed = part.trim();
            if (!trimmed.matches("(?i)[A-Z][A-Z0-9_$#]*")) {
                throw new IllegalArgumentException("EA XMI 2.1 malformed column list: "
                        + constraintName + " (" + columns + ")");
            }
            names.add(trimmed.toUpperCase(Locale.ROOT));
        }
        if (names.isEmpty() || names.stream().distinct().count() != names.size()) {
            throw new IllegalArgumentException("EA XMI 2.1 ambiguous column list: " + constraintName);
        }
        return List.copyOf(names);
    }

    private static boolean columnExists(List<EaColumn> columns, String name) {
        return columns.stream().anyMatch(column -> column.name().equalsIgnoreCase(name));
    }

    private static void validateUml21RuleCompleteness(EaTable eaTable, Table table) {
        if (eaTable.operations().stream()
                .noneMatch(op -> "true".equalsIgnoreCase(tag(op.tags(), "portable_rule")))) {
            return;
        }
        long pk = eaTable.operations().stream().filter(op -> operationKind(op) == OperationKind.PRIMARY_KEY).count();
        long uk = eaTable.operations().stream().filter(op -> operationKind(op) == OperationKind.UNIQUE_KEY).count();
        long fk = eaTable.operations().stream().filter(op -> operationKind(op) == OperationKind.FOREIGN_KEY).count();
        long ck = eaTable.operations().stream().filter(op -> operationKind(op) == OperationKind.CHECK).count();
        if (pk != (table.primaryKey().isPresent() ? 1 : 0)
                || uk != table.uniqueKeys().size()
                || fk != table.foreignKeys().size()
                || ck != table.checkConstraints().size()) {
            throw new IllegalArgumentException("EA XMI 2.1 missing physical constraints for table "
                    + eaTable.name() + ": expected PK=" + pk + ", UK=" + uk
                    + ", FK=" + fk + ", CHECK=" + ck
                    + "; actual PK=" + (table.primaryKey().isPresent() ? 1 : 0)
                    + ", UK=" + table.uniqueKeys().size()
                    + ", FK=" + table.foreignKeys().size()
                    + ", CHECK=" + table.checkConstraints().size());
        }
    }

    private static EaColumn parseColumn(
            Element attribute, int fallbackPosition, EaExtensionIndex extensionIndex) {
        Map<String, String> tags = taggedValues(attribute, extensionIndex);
        String name = sanitizeIdentifier(attribute(attribute, "name"), "COLUMN_" + (fallbackPosition + 1));
        String rawType = firstNonBlank(tag(tags, "type"), attribute(attribute, "type"), "VARCHAR2");
        int position = nonNegativeInt(tag(tags, "position"), fallbackPosition);
        int length = nonNegativeInt(tag(tags, "length"), 0);
        int precision = nonNegativeInt(tag(tags, "precision"), 0);
        Integer scale = nullableNonNegativeInt(tag(tags, "scale"));
        String lower = firstNonBlank(tag(tags, "lowerBound"), attribute(attribute, "lower"));
        String notNull = tag(tags, "notnull");
        boolean nullable = !lower.isBlank()
                ? nonNegativeInt(lower, 0) == 0
                : (notNull.isBlank() || !truthy(notNull));
        String description = normalizeDocumentation(firstNonBlank(
                tag(tags, "documentation"),
                tag(tags, "notes"),
                tag(tags, "description"),
                tag(tags, "style"),
                styleExValue(tag(tags, "styleex"), "alias")));
        String defaultExpression = initialValue(attribute, tags);
        boolean generated = truthy(tag(tags, "derived")) && !defaultExpression.isBlank();
        boolean identity = truthy(firstNonBlank(
                tag(tags, "identity"), tag(tags, "autonum"), tag(tags, "autoIncrement"),
                tag(tags, "dbAutoNum"),
                attribute(attribute, "identity"), attribute(attribute, "autonum"),
                attribute(attribute, "autoIncrement"), attribute(attribute, "dbAutoNum")));

        DataType dataType = mapDataType(rawType, length, precision, scale, tags);
        return new EaColumn(
                name,
                dataType,
                nullable,
                generated ? null : emptyToNull(defaultExpression),
                description,
                identity,
                position,
                generated ? defaultExpression : null);
    }

    private static EaOperation parseOperation(
            Element operation, EaExtensionIndex extensionIndex) {
        Map<String, String> tags = taggedValues(operation, extensionIndex);
        String name = sanitizeIdentifier(attribute(operation, "name"), "UNNAMED_OPERATION");
        String stereotype = normalizedStereotype(operation, extensionIndex);
        List<EaParameter> parameters = new ArrayList<>();
        int fallback = 0;
        for (Element parameter : classifierMembers(
                operation, "Parameter", "ownedParameter", "Parameter")) {
            String kind = firstNonBlank(
                    attribute(parameter, "kind"), attribute(parameter, "direction"), "in");
            String parameterName = attribute(parameter, "name");
            if (!"in".equalsIgnoreCase(kind) || parameterName.isBlank()) continue;
            Map<String, String> parameterTags = taggedValues(parameter, extensionIndex);
            int position = nonNegativeInt(tag(parameterTags, "pos"), fallback++);
            SortDirection direction = parseSortDirection(parameterTags);
            parameters.add(new EaParameter(
                    sanitizeIdentifier(parameterName, "COLUMN_" + (position + 1)), position, direction));
        }
        parameters.sort(Comparator.comparingInt(EaParameter::position));
        return new EaOperation(name, stereotype, List.copyOf(parameters), tags);
    }

    private static List<EaAssociation> parseAssociations(
            Document document, Map<String, EaTable> tablesById,
            EaExtensionIndex extensionIndex) {
        List<EaAssociation> result = new ArrayList<>();
        for (Element association : associationElements(document)) {
            boolean uml21ForeignKey = isUml21ForeignKeyAssociation(
                    association, extensionIndex, tablesById);
            if (!isStereotype(association, "FK", extensionIndex) && !uml21ForeignKey) continue;
            Map<String, String> tags = taggedValues(association, extensionIndex);
            String sourceOperation = "";
            String targetOperation = "";
            Matcher matcher = FK_INFO.matcher(tag(tags, "styleex"));
            if (matcher.find()) {
                sourceOperation = sanitizeIdentifier(matcher.group(1), "");
                targetOperation = sanitizeIdentifier(matcher.group(2), "");
            }

            String sourceId = "";
            String targetId = "";
            List<String> unclassifiedEndIds = new ArrayList<>();
            for (Element end : directDescendants(association, "AssociationEnd")) {
                Map<String, String> endTags = taggedValues(end, extensionIndex);
                String side = tag(endTags, "ea_end");
                String role = tag(endTags, "role");
                boolean explicitSource = "source".equalsIgnoreCase(side);
                boolean explicitTarget = "target".equalsIgnoreCase(side);
                boolean childSource = side.isBlank() && "child".equalsIgnoreCase(role);
                boolean parentTarget = side.isBlank() && "parent".equalsIgnoreCase(role);
                String endId = attribute(end, "type");

                if (explicitSource || childSource) {
                    sourceId = endId;
                    // In role-based exports the AssociationEnd name is a role/table name,
                    // not the FK operation name. Only use it for native EA source ends.
                    if (sourceOperation.isBlank() && explicitSource) {
                        sourceOperation = sanitizeIdentifier(attribute(end, "name"), "");
                    }
                } else if (explicitTarget || parentTarget) {
                    targetId = endId;
                    if (targetOperation.isBlank() && explicitTarget) {
                        targetOperation = sanitizeIdentifier(attribute(end, "name"), "");
                    }
                } else if (!endId.isBlank()) {
                    unclassifiedEndIds.add(endId);
                }
            }

            // EA XMI 2.1 stores connector endpoint identities in xmi:Extension
            // rather than UML:AssociationEnd elements. Extension endpoints are
            // authoritative because they carry explicit source/target direction.
            Element connector = extensionIndex.nodeFor(association);
            if (connector != null && "connector".equalsIgnoreCase(localName(connector))) {
                Element source = directChild(connector, "source");
                Element target = directChild(connector, "target");
                if (source != null) {
                    sourceId = firstNonBlank(sourceId, xmiIdRef(source));
                }
                if (target != null) {
                    targetId = firstNonBlank(targetId, xmiIdRef(target));
                }
            }

            // Portable/compatible XMI can omit EA's styleex/FKINFO and expose the
            // FK operation name directly on the association.
            if (sourceOperation.isBlank()) {
                String explicitConstraint = tag(tags, "constraint");
                boolean eaXmi2Connector = extensionIndex.nodeFor(association) != null;
                sourceOperation = sanitizeIdentifier(firstNonBlank(
                        explicitConstraint,
                        uml21ForeignKey ? attribute(
                                directChild(extensionIndex.nodeFor(association), "properties"), "name") : "",
                        eaXmi2Connector ? "" : attribute(association, "name")), "");
            }

            // Some compatible XMI variants provide two unlabelled AssociationEnd
            // elements. Resolve their direction only when exactly one endpoint
            // owns an FK operation with the association's exact operation name.
            if ((sourceId.isBlank() || targetId.isBlank())
                    && unclassifiedEndIds.size() == 2
                    && !sourceOperation.isBlank()) {
                String resolvedSourceOperation = sourceOperation;
                List<String> sourceCandidates = unclassifiedEndIds.stream()
                        .filter(id -> tableHasForeignKeyOperation(tablesById.get(id), resolvedSourceOperation))
                        .toList();
                if (sourceCandidates.size() == 1) {
                    sourceId = sourceCandidates.getFirst();
                    String resolvedSourceId = sourceId;
                    targetId = unclassifiedEndIds.stream()
                            .filter(id -> !id.equals(resolvedSourceId))
                            .findFirst().orElse("");
                }
            }

            List<ColumnPair> pairs = new ArrayList<>();
            Matcher pairMatcher = COLUMN_PAIR.matcher(firstNonBlank(
                    attribute(association, "name"), tag(tags, "mt")));
            while (pairMatcher.find()) {
                pairs.add(new ColumnPair(
                        sanitizeIdentifier(pairMatcher.group(1), ""),
                        sanitizeIdentifier(pairMatcher.group(2), "")));
            }

            // Generated/portable XMI exports can carry the mapping as explicit
            // sourceColumns/targetColumns tagged values instead of "A = B" text.
            if (pairs.isEmpty()) {
                List<String> sourceColumns = taggedColumnList(tag(tags, "sourceColumns"));
                List<String> targetColumns = taggedColumnList(tag(tags, "targetColumns"));
                if (sourceColumns.size() == targetColumns.size()) {
                    for (int i = 0; i < sourceColumns.size(); i++) {
                        pairs.add(new ColumnPair(sourceColumns.get(i), targetColumns.get(i)));
                    }
                }
            }

            // Another explicit portable form uses singular child/parent column tags.
            // Accept it only when both sides are present and have the same arity.
            if (pairs.isEmpty()) {
                List<String> sourceColumns = taggedColumnList(tag(tags, "fk_child_column"));
                List<String> targetColumns = taggedColumnList(tag(tags, "fk_parent_column"));
                if (!sourceColumns.isEmpty() && sourceColumns.size() == targetColumns.size()) {
                    for (int i = 0; i < sourceColumns.size(); i++) {
                        pairs.add(new ColumnPair(sourceColumns.get(i), targetColumns.get(i)));
                    }
                }
            }

            // Native EA XMI 2.1 commonly emits only the explicit child FK column
            // on the connector extension. Preserve that evidence for deterministic
            // operation binding; referenced columns are recovered later only from
            // an explicit target PK of the same arity.
            if (pairs.isEmpty()) {
                for (String sourceColumn : taggedColumnList(tag(tags, "ForeignKeyColumn"))) {
                    pairs.add(new ColumnPair(sourceColumn, ""));
                }
            }

            Element connectorForNames = extensionIndex.nodeFor(association);
            String extensionSourceName = connectorEndpointName(connectorForNames, "source");
            String extensionTargetName = connectorEndpointName(connectorForNames, "target");
            // Resolve explicit FKColumns/PKColumns before the portable rule path.
            // A non-truncated connector name is NOT evidence that an EA connector
            // uses the portable A.C -> B.K documentation dialect.
            boolean hasFkColumns = !tag(tags, "FKColumns").isBlank();
            boolean hasPkColumns = !tag(tags, "PKColumns").isBlank();
            if (hasFkColumns != hasPkColumns) {
                throw new IllegalArgumentException("EA XMI 2.1 tagged FK mapping incomplete: "
                        + attribute(association, "name"));
            }

            // EA XMI 2.1 can export a physical FK with a truncated connector
            // name but explicit FKColumns/PKColumns tags. Bind only when these
            // exact ordered columns identify one source FK and one target PK/UK.
            // Do not infer from a truncated association name or from a table PK.
            if (connectorForNames != null && hasFkColumns && hasPkColumns) {
                EaTable sourceTable = tablesById.get(sourceId);
                EaTable targetTable = tablesById.get(targetId);
                List<String> sourceColumns = taggedColumnList(tag(tags, "FKColumns"));
                List<String> targetColumns = taggedColumnList(tag(tags, "PKColumns"));
                String associationName = attribute(association, "name");
                if (sourceTable == null || targetTable == null
                        || sourceColumns.isEmpty()
                        || sourceColumns.size() != targetColumns.size()
                        || !pairs.isEmpty()
                        || !sourceTable.name().equalsIgnoreCase(extensionSourceName)
                        || !targetTable.name().equalsIgnoreCase(extensionTargetName)) {
                    throw new IllegalArgumentException("EA XMI 2.1 tagged FK mapping invalid: "
                            + associationName);
                }
                List<EaOperation> sourceRules = sourceTable.operations().stream()
                        .filter(operation -> operationKind(operation) == OperationKind.FOREIGN_KEY)
                        .filter(operation -> sameColumns(operationColumns(operation), sourceColumns))
                        .toList();
                List<EaOperation> targetKeys = targetTable.operations().stream()
                        .filter(operation -> operationKind(operation) == OperationKind.PRIMARY_KEY
                                || operationKind(operation) == OperationKind.UNIQUE_KEY)
                        .filter(operation -> sameColumns(operationColumns(operation), targetColumns))
                        .toList();
                if (sourceRules.size() != 1 || targetKeys.size() != 1) {
                    throw new IllegalArgumentException("EA XMI 2.1 tagged FK ambiguous: "
                            + associationName + " sourceRules=" + sourceRules.size()
                            + " targetKeys=" + targetKeys.size());
                }
                for (int i = 0; i < sourceColumns.size(); i++) {
                    String src = sourceColumns.get(i);
                    String dst = targetColumns.get(i);
                    if (!columnExists(sourceTable.columns(), src)
                            || !columnExists(targetTable.columns(), dst)) {
                        throw new IllegalArgumentException("EA XMI 2.1 tagged FK column missing: "
                                + associationName + " " + src + " -> " + dst);
                    }
                    pairs.add(new ColumnPair(src, dst));
                }
                sourceOperation = sourceRules.getFirst().name();
                targetOperation = targetKeys.getFirst().name();

                // If both dialects are supplied, they must not contradict the
                // authoritative, ordered connector column mapping.
                String documentedLink = tag(tags, "documentation");
                if (documentedLink.contains("->")) {
                    PortableLink link = parseUml21ConnectorMapping(documentedLink, sourceOperation);
                    if (!sourceTable.name().equalsIgnoreCase(link.source().tableName())
                            || !targetTable.name().equalsIgnoreCase(link.target().tableName())
                            || !sameColumns(sourceColumns, link.source().columns())
                            || !sameColumns(targetColumns, link.target().columns())) {
                        throw new IllegalArgumentException("EA XMI 2.1 conflicting FK evidence: "
                                + associationName);
                    }
                }
            }

            if (uml21ForeignKey && pairs.isEmpty()) {
                // This XMI 2.1 dialect stores FK pairs in connector documentation
                // (e.g. A.C1,C2 -> B.K1,K2). Enforce that mapping and the owning
                // FK rule agree rather than silently losing referential integrity.
                PortableLink link = parseUml21ConnectorMapping(
                        tag(tags, "documentation"), sourceOperation);
                EaTable sourceTable = tablesById.get(sourceId);
                EaTable targetTable = tablesById.get(targetId);
                if (sourceTable == null || targetTable == null
                        || !sourceTable.name().equalsIgnoreCase(link.source().tableName())
                        || !targetTable.name().equalsIgnoreCase(link.target().tableName())
                        || !sourceTable.name().equalsIgnoreCase(extensionSourceName)
                        || !targetTable.name().equalsIgnoreCase(extensionTargetName)) {
                    throw new IllegalArgumentException("EA XMI 2.1 FK endpoint mismatch: "
                            + sourceOperation);
                }
                String documentedForeignKeyName = sourceOperation;
                List<EaOperation> foreignKeys = sourceTable.operations().stream()
                        .filter(operation -> operationKind(operation) == OperationKind.FOREIGN_KEY)
                        .filter(operation -> operation.name().equalsIgnoreCase(documentedForeignKeyName))
                        .toList();
                if (foreignKeys.size() != 1
                        || !sameColumns(foreignKeys.getFirst().parameters().stream()
                                        .map(EaParameter::name).toList(), link.source().columns())) {
                    throw new IllegalArgumentException("EA XMI 2.1 FK rule/connector mismatch: "
                            + sourceOperation);
                }
                EaOperation rule = foreignKeys.getFirst();
                String declaredTarget = tag(rule.tags(), "portableTargetTable");
                List<String> declaredColumns = taggedColumnList(
                        tag(rule.tags(), "portableReferencedColumns"));
                if ((!declaredTarget.isBlank()
                        && !declaredTarget.equalsIgnoreCase(link.target().tableName()))
                        || (!declaredColumns.isEmpty()
                        && !sameColumns(declaredColumns, link.target().columns()))) {
                    throw new IllegalArgumentException("EA XMI 2.1 FK referenced key mismatch: "
                            + sourceOperation);
                }
                if (!pairs.isEmpty() || link.source().columns().size() != link.target().columns().size()) {
                    throw new IllegalArgumentException("EA XMI 2.1 conflicting FK mapping: "
                            + sourceOperation);
                }
                boolean referencesDeclaredKey = targetTable.operations().stream()
                        .filter(operation -> operationKind(operation) == OperationKind.PRIMARY_KEY
                                || operationKind(operation) == OperationKind.UNIQUE_KEY)
                        .anyMatch(operation -> sameColumns(operation.parameters().stream()
                                .map(EaParameter::name).toList(), link.target().columns()));
                if (!referencesDeclaredKey) {
                    throw new IllegalArgumentException("EA XMI 2.1 FK does not reference a PK/UK: "
                            + sourceOperation + " -> " + link.target().tableName());
                }
                for (int i = 0; i < link.source().columns().size(); i++) {
                    String src = link.source().columns().get(i);
                    String dst = link.target().columns().get(i);
                    if (!columnExists(sourceTable.columns(), src)
                            || !columnExists(targetTable.columns(), dst)) {
                        throw new IllegalArgumentException("EA XMI 2.1 FK column not found: "
                                + sourceOperation + " " + src + " -> " + dst);
                    }
                    pairs.add(new ColumnPair(src, dst));
                }
            }

            result.add(new EaAssociation(
                    firstNonBlank(attribute(association, "xmi.id"), attribute(association, "xmi:id"), ""),
                    sourceId,
                    targetId,
                    sourceOperation,
                    targetOperation,
                    firstNonBlank(tag(tags, "ea_sourceName"), tag(tags, "sourceTable"),
                            extensionSourceName, ""),
                    firstNonBlank(tag(tags, "ea_targetName"), tag(tags, "targetTable"),
                            extensionTargetName, ""),
                    List.copyOf(pairs),
                    tags));
        }
        return List.copyOf(result);
    }

    private static boolean isUml21ForeignKeyAssociation(
            Element association, EaExtensionIndex extensionIndex,
            Map<String, EaTable> tablesById) {
        if (!"packagedElement".equals(localName(association))
                || !isXmiType(association, "Association")) return false;
        Element connector = extensionIndex.nodeFor(association);
        if (connector == null || !"connector".equals(localName(connector))) return false;
        String name = sanitizeIdentifier(
                attribute(directChild(connector, "properties"), "name"), "");
        if (!name.startsWith("FK_")) return false;
        // Only a connector whose source has an explicit FK ownedRule is part of
        // the physical XMI 2.1 contract; reject missing or conflicting endpoints
        // later instead of importing arbitrary UML associations.
        Element source = directChild(connector, "source");
        EaTable table = tablesById.get(xmiIdRef(source));
        return table != null && table.operations().stream()
                .anyMatch(op -> operationKind(op) == OperationKind.FOREIGN_KEY
                        && op.name().equalsIgnoreCase(name));
    }

    private static PortableLink parseUml21ConnectorMapping(String documentation, String constraintName) {
        String[] sides = documentation.split("\\s*->\\s*", -1);
        if (sides.length != 2) {
            throw new IllegalArgumentException("EA XMI 2.1 connector mapping missing: "
                    + constraintName);
        }
        return new PortableLink(
                parseUml21ConnectorEndpoint(sides[0], constraintName),
                parseUml21ConnectorEndpoint(sides[1], constraintName));
    }

    private static PortableEndpoint parseUml21ConnectorEndpoint(
            String value, String constraintName) {
        Matcher matcher = UML21_CONNECTOR_ENDPOINT.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("EA XMI 2.1 connector endpoint malformed: "
                    + constraintName + " (" + value + ")");
        }
        return new PortableEndpoint(
                matcher.group(1).toUpperCase(Locale.ROOT),
                parseUml21Columns(matcher.group(2), constraintName));
    }

    private static boolean tableHasForeignKeyOperation(EaTable table, String operationName) {
        if (table == null || operationName == null || operationName.isBlank()) return false;
        return table.operations().stream()
                .filter(operation -> operationKind(operation) == OperationKind.FOREIGN_KEY)
                .anyMatch(operation -> operation.name().equalsIgnoreCase(operationName));
    }

    /**
     * Binds EA associations to an FK operation using source-column identity in
     * addition to the EA operation name. Native EA exports may truncate two
     * different FK operation names to the same identifier (and even repeat the
     * EA GUID). Treating the name as an identity would lose both relationships.
     *
     * <p>Never recover an association if source column evidence maps to more
     * than one operation. A single FK operation associated with multiple
     * distinct targets remains an error: neither the name nor the columns can
     * distinguish the intended physical reference.</p>
     */
    private static Map<String, EaAssociation> indexAssociations(
            Map<String, EaTable> tablesById,
            List<EaAssociation> associations,
            List<String> warnings) {

        Map<String, List<AssociationBinding>> bindings = new LinkedHashMap<>();

        for (EaAssociation association : associations) {
            EaTable sourceTable = resolveAssociationTable(
                    tablesById, association.sourceTableId(), association.sourceTableName());
            if (sourceTable == null) continue;

            List<EaOperation> operations = sourceTable.operations().stream()
                    .filter(operation -> operationKind(operation) == OperationKind.FOREIGN_KEY)
                    .toList();
            List<String> sourceColumns = association.columnPairs().stream()
                    .map(ColumnPair::source)
                    .toList();
            List<EaOperation> named = operations.stream()
                    .filter(operation -> !association.sourceOperation().isBlank())
                    .filter(operation -> operation.name().equalsIgnoreCase(association.sourceOperation()))
                    .toList();

            // If the association declares its source columns, those columns
            // MUST match the selected operation. A truncated name alone is
            // insufficient evidence, even when there is only one name match.
            List<EaOperation> candidates;
            if (!sourceColumns.isEmpty()) {
                List<EaOperation> matchingNamed = named.stream()
                        .filter(operation -> sameColumns(operationColumns(operation), sourceColumns))
                        .toList();
                candidates = matchingNamed.isEmpty()
                        ? operations.stream()
                                .filter(operation -> sameColumns(operationColumns(operation), sourceColumns))
                                .toList()
                        : matchingNamed;
            } else {
                // No column evidence: retain legacy name-only recovery ONLY
                // when exactly one FK operation has that name.
                candidates = named;
            }

            if (candidates.size() > 1) {
                warnings.add("EA_FK_ASSOCIATION_STRUCTURAL_MATCH_AMBIGUOUS|table="
                        + sourceTable.name()
                        + "|associationId=" + association.associationId()
                        + "|associationSourceOperation=" + association.sourceOperation()
                        + "|columns=" + String.join(",", sourceColumns)
                        + "|candidates=" + candidates.stream()
                                .map(operation -> operation.name() + "["
                                        + String.join(",", operationColumns(operation)) + "]")
                                .collect(java.util.stream.Collectors.joining(",")));
                continue;
            }
            if (candidates.isEmpty()) continue;

            EaOperation operation = candidates.getFirst();
            boolean byColumns = !association.sourceOperation().isBlank()
                    && !operation.name().equalsIgnoreCase(association.sourceOperation());
            // Source columns are part of the key. Two FK operations whose
            // source columns differ cannot collide merely because EA reused
            // their truncated operation name / GUID.
            bindings.computeIfAbsent(operationKey(sourceTable.xmiId(), operation),
                            ignored -> new ArrayList<>())
                    .add(new AssociationBinding(sourceTable, operation, association, byColumns));
        }

        Map<String, EaAssociation> result = new HashMap<>();
        for (Map.Entry<String, List<AssociationBinding>> entry : bindings.entrySet()) {
            List<AssociationBinding> candidates = entry.getValue();
            AssociationBinding first = candidates.getFirst();
            if (candidates.size() > 1) {
                String associationsText = candidates.stream()
                        .map(binding -> associationSignature(binding.association()))
                        .collect(java.util.stream.Collectors.joining(";"));
                warnings.add("EA_FK_ASSOCIATION_CONFLICT|table="
                        + first.sourceTable().name()
                        + "|foreignKey=" + first.operation().name()
                        + "|associationCount=" + candidates.size()
                        + "|associations=" + associationsText);
                continue;
            }

            result.put(entry.getKey(), first.association());
            List<String> sourceColumns = operationColumns(first.operation());
            if (first.recoveredByColumns()) {
                warnings.add("EA_FK_ASSOCIATION_OPERATION_MISMATCH_RECOVERED|table="
                        + first.sourceTable().name()
                        + "|foreignKey=" + first.operation().name()
                        + "|associationId=" + first.association().associationId()
                        + "|associationSourceOperation=" + first.association().sourceOperation()
                        + "|columns=" + String.join(",", sourceColumns));
            }
            if (first.sourceTable().operations().stream()
                    .filter(operation -> operationKind(operation) == OperationKind.FOREIGN_KEY)
                    .filter(operation -> operation.name().equalsIgnoreCase(first.operation().name()))
                    .count() > 1) {
                warnings.add("EA_FK_SOURCE_NAME_COLLISION_RECOVERED|table="
                        + first.sourceTable().name()
                        + "|foreignKey=" + first.operation().name()
                        + "|columns=" + String.join(",", sourceColumns)
                        + "|associationId=" + first.association().associationId()
                        + "|target=" + firstNonBlank(first.association().targetTableName(),
                                first.association().targetTableId(), "UNRESOLVED"));
            }
        }

        return result;
    }

    private static List<String> operationColumns(EaOperation operation) {
        return operation.parameters().stream().map(EaParameter::name).toList();
    }

    private static String associationSignature(EaAssociation association) {
        String mapping = association.columnPairs().stream()
                .map(pair -> pair.source() + "->" + pair.target())
                .collect(java.util.stream.Collectors.joining(","));
        return firstNonBlank(association.associationId(), "NO_ID")
                + ":" + firstNonBlank(association.targetTableName(), association.targetTableId(), "UNRESOLVED")
                + "[" + mapping + "]";
    }

    private static EaTable resolveAssociationTable(
            Map<String, EaTable> tablesById, String tableId, String tableName) {
        EaTable byId = tablesById.get(tableId);
        if (byId != null) return byId;
        if (tableName == null || tableName.isBlank()) return null;
        return tablesById.values().stream()
                .filter(table -> table.name().equalsIgnoreCase(tableName))
                .findFirst()
                .orElse(null);
    }

    private static boolean sameColumns(List<String> left, List<String> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            if (!left.get(i).equalsIgnoreCase(right.get(i))) return false;
        }
        return true;
    }

    private static List<String> taggedColumnList(String value) {
        if (value == null || value.isBlank()) return List.of();
        return java.util.Arrays.stream(value.split("[,;]"))
                .map(column -> sanitizeIdentifier(column, ""))
                .filter(column -> !column.isBlank())
                .toList();
    }

    private static Table buildTable(
            EaTable eaTable,
            Map<String, EaTable> tablesById,
            Map<String, EaAssociation> associationBySourceOperation,
            List<String> warnings,
            boolean primaryKeyAsIdentity) {

        EaOperation primaryKey = eaTable.operations().stream()
                .filter(operation -> operationKind(operation) == OperationKind.PRIMARY_KEY)
                .findFirst().orElse(null);
        Set<String> primaryKeyColumns = primaryKey == null
                ? Set.of()
                : primaryKey.parameters().stream()
                        .map(EaParameter::name)
                        .map(value -> value.toUpperCase(Locale.ROOT))
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        Set<String> foreignKeyColumns = eaTable.operations().stream()
                .filter(operation -> operationKind(operation) == OperationKind.FOREIGN_KEY)
                .flatMap(operation -> operation.parameters().stream())
                .map(EaParameter::name)
                .map(value -> value.toUpperCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());

        Table.Builder builder = Table.builder(eaTable.schema(), eaTable.name())
                .persianName(eaTable.persianName())
                .description(eaTable.description());
        boolean explicitUml21Rules = eaTable.operations().stream()
                .anyMatch(operation -> "true".equalsIgnoreCase(tag(operation.tags(), "portable_rule")));
        for (EaColumn column : eaTable.columns()) {
            String normalizedColumnName = column.name().toUpperCase(Locale.ROOT);
            boolean inferredIdentity = primaryKeyAsIdentity
                    && primaryKeyColumns.contains(normalizedColumnName)
                    && !foreignKeyColumns.contains(normalizedColumnName)
                    && identityInferenceCompatible(column.dataType());
            // This is not generic PK identity inference. The source XMI 2.1
            // explicitly declares a sequence NEXTVAL default for this integer
            // PK. Preserve that source expression for Oracle and map the logical
            // identity to AUTO_INCREMENT on MySQL/MariaDB (which reject NEXTVAL).
            boolean explicitSourceIdentity = explicitUml21Rules
                    && primaryKeyColumns.contains(normalizedColumnName)
                    && !foreignKeyColumns.contains(normalizedColumnName)
                    && identityInferenceCompatible(column.dataType())
                    && column.defaultValue() != null
                    && UML21_SEQUENCE_NEXTVAL.matcher(column.defaultValue().trim()).matches();
            builder.addColumn(new Column(
                    Identifier.of(column.name()),
                    column.dataType(),
                    inferredIdentity ? false : column.nullable(),
                    new DefaultValue(inferredIdentity ? null : column.defaultValue()),
                    new Description(column.description()),
                    column.identity() || inferredIdentity || explicitSourceIdentity,
                    column.position() + 1,
                    inferredIdentity ? null : column.generatedExpression()));
        }

        if (primaryKey != null && !primaryKey.parameters().isEmpty()) {
            builder.primaryKey(new PrimaryKey(
                    Identifier.of(primaryKey.name()), identifiers(primaryKey.parameters()),
                    truthy(tag(primaryKey.tags(), "deferrable")),
                    truthy(tag(primaryKey.tags(), "initiallyDeferred"))));
        }

        // A native EA model may define two UNIQUE operations for the same
        // ordered column set. The canonical naming policy derives names from
        // columns, not the EA operation name, so emitting both would generate
        // two physically identical constraints in every SQL dialect.
        Map<String, EaOperation> uniqueByColumnSignature = new LinkedHashMap<>();
        warnReusedFkOperationGuids(eaTable, warnings);
        for (EaOperation operation : eaTable.operations()) {
            OperationKind kind = operationKind(operation);
            switch (kind) {
                case UNIQUE_KEY -> {
                    if (operation.parameters().isEmpty()) continue;
                    String signature = operation.parameters().stream()
                            .map(parameter -> parameter.name().toUpperCase(java.util.Locale.ROOT))
                            .collect(java.util.stream.Collectors.joining(","));
                    EaOperation prior = uniqueByColumnSignature.putIfAbsent(signature, operation);
                    if (prior == null) {
                        addUniqueKey(builder, operation);
                    } else if (truthy(tag(prior.tags(), "deferrable"))
                            == truthy(tag(operation.tags(), "deferrable"))
                            && truthy(tag(prior.tags(), "initiallyDeferred"))
                            == truthy(tag(operation.tags(), "initiallyDeferred"))) {
                        warnings.add("EA_DUPLICATE_UNIQUE_KEY_COLLAPSED|table=" + eaTable.name()
                                + "|kept=" + prior.name()
                                + "|duplicate=" + operation.name()
                                + "|columns=" + signature);
                    } else {
                        // Two differing enforcement policies cannot be safely
                        // collapsed or rendered with the same physical name.
                        throw new IllegalArgumentException(
                                "EA_UNIQUE_KEY_DEFINITION_CONFLICT|table=" + eaTable.name()
                                + "|first=" + prior.name()
                                + "|second=" + operation.name()
                                + "|columns=" + signature);
                    }
                }
                case INDEX, UNIQUE_INDEX -> addIndex(builder, operation, kind == OperationKind.UNIQUE_INDEX);
                case CHECK -> addCheck(builder, eaTable, operation, warnings);
                case FOREIGN_KEY -> addForeignKey(
                        builder, eaTable, operation, tablesById,
                        associationBySourceOperation, warnings);
                default -> { }
            }
        }
        return builder.build();
    }


    private static void addCheck(
            Table.Builder builder, EaTable table, EaOperation operation, List<String> warnings) {
        String expression = normalizeCheckExpression(firstNonBlank(
                tag(operation.tags(), "expression"),
                tag(operation.tags(), "condition"),
                tag(operation.tags(), "check"),
                tag(operation.tags(), "definition"),
                tag(operation.tags(), "body"),
                tag(operation.tags(), "code")));
        if (expression.isBlank()) {
            String documentation = normalizeDocumentation(tag(operation.tags(), "documentation"));
            if (looksLikeCheckExpression(documentation)
                    || !recoverDeterministicEaCheckProse(documentation, table).equals(documentation)) {
                expression = normalizeCheckExpression(documentation);
                warnings.add("EA_CHECK_EXPRESSION_RECOVERED_FROM_DOCUMENTATION|table="
                        + table.name() + "|check=" + operation.name());
            }
        }
        if (!expression.isBlank()) {
            String recovered = recoverDeterministicEaCheckProse(expression, table);
            if (!recovered.equals(expression)) {
                warnings.add("EA_CHECK_EXPRESSION_RECOVERED_FROM_PROSE|table="
                        + table.name() + "|check=" + operation.name());
                expression = recovered;
            }
        }
        if (expression.isBlank()) {
            warnings.add("EA_CHECK_EXPRESSION_UNRESOLVED|table=" + table.name()
                    + "|check=" + operation.name());
            return;
        }
        builder.addCheck(new CheckConstraint(Identifier.of(operation.name()), expression));
    }

    /** Convert only closed, unambiguous row-local predicates from EA prose. */
    private static String recoverDeterministicEaCheckProse(String expression, EaTable table) {
        Matcher literalNull = EA_CHECK_IFF_LITERAL_NULL.matcher(expression);
        if (literalNull.matches() && hasCheckColumns(table, literalNull.group(1), literalNull.group(3))) {
            String a = literalNull.group(1);
            String literal = literalNull.group(2);
            String b = literalNull.group(3);
            // A nullable left operand makes SQL's three-valued logic ambiguous:
            // no conversion unless the source model declares it NOT NULL.
            if (table.columns().stream().filter(c -> c.name().equalsIgnoreCase(a))
                    .allMatch(c -> !c.nullable())) {
                return "((" + a + " = " + literal + " AND " + b + " IS NULL) OR ("
                        + a + " <> " + literal + " AND " + b + " IS NOT NULL))";
            }
        }
        Matcher nullNull = EA_CHECK_IFF_NULL_NULL.matcher(expression);
        if (nullNull.matches() && hasCheckColumns(table, nullNull.group(1), nullNull.group(2))) {
            return bothNullOrBothNotNull(nullNull.group(1), nullNull.group(2));
        }
        Matcher both = EA_CHECK_BOTH_NULL_OR_POPULATED.matcher(expression);
        if (both.matches() && hasCheckColumns(table, both.group(1), both.group(2))) {
            return bothNullOrBothNotNull(both.group(1), both.group(2));
        }
        return expression;
    }

    private static boolean hasCheckColumns(EaTable table, String first, String second) {
        return table.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(first))
                && table.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(second));
    }

    private static String bothNullOrBothNotNull(String first, String second) {
        return "((" + first + " IS NULL AND " + second + " IS NULL) OR ("
                + first + " IS NOT NULL AND " + second + " IS NOT NULL))";
    }

    /** Report, but never rewrite, EA GUIDs reused by distinct FK operations. */
    private static void warnReusedFkOperationGuids(EaTable table, List<String> warnings) {
        Map<String, List<EaOperation>> byGuid = new LinkedHashMap<>();
        for (EaOperation operation : table.operations()) {
            if (operationKind(operation) != OperationKind.FOREIGN_KEY) continue;
            String guid = tag(operation.tags(), "ea_guid");
            if (guid == null || guid.isBlank()) continue;
            byGuid.computeIfAbsent(guid.toUpperCase(java.util.Locale.ROOT),
                            ignored -> new ArrayList<>())
                    .add(operation);
        }
        for (Map.Entry<String, List<EaOperation>> entry : byGuid.entrySet()) {
            if (entry.getValue().size() < 2) continue;
            warnings.add("EA_FK_OPERATION_GUID_REUSED|table=" + table.name()
                    + "|eaGuid=" + entry.getKey()
                    + "|foreignKeys=" + entry.getValue().stream()
                            .map(operation -> operation.name() + "["
                                    + String.join(",", operationColumns(operation)) + "]")
                            .collect(java.util.stream.Collectors.joining(",")));
        }
    }

    private static void addUniqueKey(Table.Builder builder, EaOperation operation) {
        if (operation.parameters().isEmpty()) return;
        builder.addUniqueKey(new UniqueKey(
                Identifier.of(operation.name()),
                identifiers(operation.parameters()),
                truthy(tag(operation.tags(), "deferrable")),
                truthy(tag(operation.tags(), "initiallyDeferred"))));
    }

    private static void addIndex(Table.Builder builder, EaOperation operation, boolean forceUnique) {
        if (operation.parameters().isEmpty()) return;
        List<IndexColumn> columns = operation.parameters().stream()
                .map(parameter -> new IndexColumn(Identifier.of(parameter.name()), parameter.direction()))
                .toList();
        builder.addIndex(new Index(
                Identifier.of(operation.name()),
                columns,
                indexType(operation, forceUnique),
                Description.empty()));
    }

    private static void addForeignKey(
            Table.Builder builder,
            EaTable eaTable,
            EaOperation operation,
            Map<String, EaTable> tablesById,
            Map<String, EaAssociation> associationBySourceOperation,
            List<String> warnings) {

        EaAssociation association = associationBySourceOperation.get(
                operationKey(eaTable.xmiId(), operation));
        if (association == null) {
            if (!hasAssociationConflict(warnings, eaTable.name(), operation.name())) {
                warnings.add("EA_FK_ASSOCIATION_NOT_FOUND|table=" + eaTable.name()
                        + "|foreignKey=" + operation.name());
            }
            return;
        }

        EaTable target = tablesById.get(association.targetTableId());
        String targetName = target == null
                ? sanitizeIdentifier(association.targetTableName(), "UNRESOLVED_TABLE")
                : target.name();
        String targetSchema = target == null ? eaTable.schema() : target.schema();

        List<String> localColumns = operation.parameters().stream().map(EaParameter::name).toList();
        if (localColumns.isEmpty()) {
            localColumns = association.columnPairs().stream().map(ColumnPair::source).toList();
        }

        List<String> referencedColumns = List.of();
        EaOperation declaredTargetKey = null;
        if (target != null) {
            declaredTargetKey = target.operations().stream()
                    .filter(candidate -> candidate.name().equalsIgnoreCase(association.targetOperation()))
                    .findFirst().orElse(null);
            if (declaredTargetKey != null) {
                referencedColumns = operationColumns(declaredTargetKey);
            }
        }
        List<String> pairTargetColumns = association.columnPairs().stream()
                .map(ColumnPair::target)
                .filter(value -> value != null && !value.isBlank())
                .toList();
        if (declaredTargetKey != null && !referencedColumns.isEmpty()
                && !pairTargetColumns.isEmpty()
                && !sameColumns(referencedColumns, pairTargetColumns)) {
            // The connector's explicit source->target columns contradict the
            // named target operation (commonly DST=PK_... on an EA FK that
            // actually points to a UK). Recover ONLY if the complete pair map
            // agrees with the FK source operation and targets a declared PK/UK.
            List<String> pairSourceColumns = association.columnPairs().stream()
                    .map(ColumnPair::source).toList();
            EaOperation matchingTargetKey = null;
            if (target != null && sameColumns(localColumns, pairSourceColumns)
                    && pairTargetColumns.size() == localColumns.size()) {
                matchingTargetKey = target.operations().stream()
                        .filter(candidate -> operationKind(candidate) == OperationKind.PRIMARY_KEY
                                || operationKind(candidate) == OperationKind.UNIQUE_KEY)
                        .filter(candidate -> sameColumns(
                                operationColumns(candidate), pairTargetColumns))
                        .findFirst().orElse(null);
            }
            if (matchingTargetKey == null) {
                warnings.add("EA_FK_TARGET_KEY_MAPPING_CONFLICT|table=" + eaTable.name()
                        + "|foreignKey=" + operation.name()
                        + "|target=" + targetName
                        + "|declaredTargetKey=" + association.targetOperation()
                        + "|declaredColumns=" + String.join(",", referencedColumns)
                        + "|associationColumns=" + String.join(",", pairTargetColumns));
                return; // Fail closed: never guess or render an invalid FK.
            }
            warnings.add("EA_FK_TARGET_KEY_MAPPING_RECOVERED|table=" + eaTable.name()
                    + "|foreignKey=" + operation.name()
                    + "|target=" + targetName
                    + "|declaredTargetKey=" + association.targetOperation()
                    + "|declaredColumns=" + String.join(",", referencedColumns)
                    + "|associationColumns=" + String.join(",", pairTargetColumns)
                    + "|matchedKey=" + matchingTargetKey.name());
            referencedColumns = pairTargetColumns;
        }
        if (referencedColumns.isEmpty()) {
            referencedColumns = pairTargetColumns;
        }
        if (referencedColumns.isEmpty() && target != null && !localColumns.isEmpty()) {
            int localArity = localColumns.size();
            List<EaOperation> targetPrimaryKeys = target.operations().stream()
                    .filter(candidate -> operationKind(candidate) == OperationKind.PRIMARY_KEY)
                    .filter(candidate -> candidate.parameters().size() == localArity)
                    .toList();
            if (targetPrimaryKeys.size() == 1) {
                referencedColumns = targetPrimaryKeys.getFirst().parameters().stream()
                        .map(EaParameter::name)
                        .toList();
                warnings.add("EA_XMI21_FK_REFERENCED_COLUMNS_RECOVERED_FROM_TARGET_PK|table="
                        + eaTable.name()
                        + "|foreignKey=" + operation.name()
                        + "|target=" + target.name()
                        + "|columns=" + String.join(",", referencedColumns));
            }
        }

        if (localColumns.isEmpty() || referencedColumns.isEmpty()
                || localColumns.size() != referencedColumns.size()) {
            warnings.add("EA_FK_COLUMNS_UNRESOLVED|table=" + eaTable.name()
                    + "|foreignKey=" + operation.name());
            return;
        }

        builder.addForeignKey(new ForeignKey(
                Identifier.of(operation.name()),
                localColumns.stream().map(Identifier::of).toList(),
                QualifiedName.of(targetSchema, targetName),
                referencedColumns.stream().map(Identifier::of).toList(),
                referentialAction(firstNonBlank(
                        tag(operation.tags(), "Delete"), tag(operation.tags(), "onDelete"),
                        tag(association.tags(), "Delete"), propertyAction(operation.tags(), "Delete"))),
                referentialAction(firstNonBlank(
                        tag(operation.tags(), "Update"), tag(operation.tags(), "onUpdate"),
                        tag(association.tags(), "Update"), propertyAction(operation.tags(), "Update"))),
                truthy(tag(operation.tags(), "deferrable")),
                truthy(tag(operation.tags(), "initiallyDeferred")),
                true,
                false));
    }


    private static boolean hasAssociationConflict(
            List<String> warnings, String tableName, String foreignKeyName) {
        String marker = "EA_FK_ASSOCIATION_CONFLICT|table=" + tableName
                + "|foreignKey=" + foreignKeyName + "|";
        return warnings.stream().anyMatch(warning -> warning.startsWith(marker));
    }

    private static OperationKind operationKind(EaOperation operation) {
        String stereotype = operation.stereotype().replaceAll("[^A-Z0-9]", "");
        return switch (stereotype) {
            case "PK", "PRIMARYKEY" -> OperationKind.PRIMARY_KEY;
            case "FK", "FOREIGNKEY" -> OperationKind.FOREIGN_KEY;
            case "UK", "UNIQUE", "UNIQUEKEY", "UNIQUECONSTRAINT" -> OperationKind.UNIQUE_KEY;
            case "UNIQUEINDEX", "UI", "UX" -> OperationKind.UNIQUE_INDEX;
            case "INDEX", "IDX" -> uniqueByNameOrTag(operation)
                    ? OperationKind.UNIQUE_INDEX : OperationKind.INDEX;
            case "CHECK", "CK", "CHECKCONSTRAINT" -> OperationKind.CHECK;
            default -> OperationKind.OTHER;
        };
    }

    private static boolean uniqueByNameOrTag(EaOperation operation) {
        String name = operation.name().toUpperCase(Locale.ROOT);
        return name.startsWith("UX_") || name.startsWith("UI_")
                || truthy(tag(operation.tags(), "unique"))
                || "UNIQUE".equalsIgnoreCase(tag(operation.tags(), "indexType"));
    }

    private static IndexType indexType(EaOperation operation, boolean forceUnique) {
        if (forceUnique || uniqueByNameOrTag(operation)) return IndexType.UNIQUE;
        String value = firstNonBlank(
                tag(operation.tags(), "indexType"), tag(operation.tags(), "type"), operation.name())
                .toUpperCase(Locale.ROOT);
        if (value.contains("BITMAP")) return IndexType.BITMAP;
        if (value.contains("FUNCTION")) return IndexType.FUNCTION_BASED;
        if (value.contains("NONCLUSTERED")) return IndexType.NONCLUSTERED;
        if (value.contains("CLUSTERED")) return IndexType.CLUSTERED;
        return IndexType.NORMAL;
    }

    private static DataType mapDataType(
            String rawType,
            int length,
            int precision,
            Integer scale,
            Map<String, String> tags) {
        String normalized = rawType.trim().toUpperCase(Locale.ROOT)
                .replaceAll("\\s+", " ");
        LengthSemantics inlineLengthSemantics = inlineLengthSemantics(normalized);
        InlineType inlineType = inlineType(normalized);
        if (inlineType != null) {
            normalized = inlineType.baseType();
            if (length <= 0 && inlineType.length() != null) length = inlineType.length();
            if (precision <= 0 && inlineType.precision() != null) precision = inlineType.precision();
            if (scale == null && inlineType.scale() != null) scale = inlineType.scale();
        }
        String canonicalName = switch (normalized) {
            case "VARCHAR", "VARCHAR2" -> "VARCHAR2";
            case "NVARCHAR", "NVARCHAR2" -> "NVARCHAR2";
            case "DECIMAL", "NUMERIC", "NUMBER" -> "NUMBER";
            case "INTEGER", "INT", "SMALLINT", "BIGINT" -> normalized;
            case "TIMESTAMP WITH TIME ZONE" -> "TIMESTAMP_WITH_TIME_ZONE";
            case "TIMESTAMP WITH LOCAL TIME ZONE" -> "TIMESTAMP_WITH_LOCAL_TIME_ZONE";
            case "DOUBLE PRECISION" -> "DOUBLE";
            default -> sanitizeIdentifier(normalized.replace(' ', '_'), "VARCHAR2");
        };

        if (isCharacterType(canonicalName) || "RAW".equals(canonicalName)) {
            int effectiveLength = length > 0 ? length : (precision > 0 ? precision : 255);
            return new DataType(
                    Identifier.of(canonicalName),
                    effectiveLength,
                    inlineLengthSemantics == LengthSemantics.DEFAULT
                            ? lengthSemantics(tags)
                            : inlineLengthSemantics,
                    null,
                    null);
        }
        if (isNumericType(canonicalName)) {
            if (precision > 0) {
                Integer effectiveScale = scale == null ? null : Math.min(scale, precision);
                return new DataType(
                        Identifier.of(canonicalName), null, LengthSemantics.DEFAULT,
                        precision, effectiveScale);
            }
            return DataType.simple(canonicalName);
        }
        if (isTemporalType(canonicalName)) {
            // EA XMI 1.1 stores TIMESTAMP fractional-second precision in its
            // attribute `length` tag (e.g. length=6, precision=0). XMI 2.1 may
            // express it as TIMESTAMP(6) or in the precision property instead.
            // Do not silently discard either representation or conflicting values.
            if (length > 0 && precision > 0 && length != precision) {
                throw new IllegalArgumentException("Conflicting EA temporal precision: "
                        + canonicalName + " length=" + length + " precision=" + precision);
            }
            int temporalPrecision = precision > 0 ? precision : length;
            if (temporalPrecision > 0) {
                return new DataType(Identifier.of(canonicalName), null,
                        LengthSemantics.DEFAULT, temporalPrecision, null);
            }
        }
        return DataType.simple(canonicalName);
    }

    private static InlineType inlineType(String normalized) {
        Matcher characterWithSemantics = Pattern.compile(
                "^([A-Z][A-Z0-9_]*)\\((\\d+)\\s+(CHAR|BYTE)\\)$")
                .matcher(normalized);
        if (characterWithSemantics.matches()) {
            return new InlineType(
                    characterWithSemantics.group(1).trim(),
                    Integer.parseInt(characterWithSemantics.group(2)), null, null);
        }

        Matcher timestampWithZone = Pattern.compile(
                "^TIMESTAMP\\((\\d+)\\)\\s+WITH\\s+(LOCAL\\s+)?TIME\\s+ZONE$")
                .matcher(normalized);
        if (timestampWithZone.matches()) {
            String base = timestampWithZone.group(2) == null
                    ? "TIMESTAMP WITH TIME ZONE"
                    : "TIMESTAMP WITH LOCAL TIME ZONE";
            return new InlineType(
                    base, null, Integer.parseInt(timestampWithZone.group(1)), null);
        }

        Matcher matcher = Pattern.compile(
                "^([A-Z][A-Z0-9_ ]*)\\((\\d+)(?:\\s*,\\s*(\\d+))?\\)$")
                .matcher(normalized);
        if (!matcher.matches()) return null;
        String baseType = matcher.group(1).trim();
        int first = Integer.parseInt(matcher.group(2));
        Integer second = matcher.group(3) == null ? null : Integer.parseInt(matcher.group(3));
        boolean character = Set.of(
                "VARCHAR", "VARCHAR2", "NVARCHAR", "NVARCHAR2", "CHAR", "NCHAR", "RAW")
                .contains(baseType);
        boolean numeric = Set.of("NUMBER", "NUMERIC", "DECIMAL").contains(baseType);
        boolean temporal = baseType.startsWith("TIMESTAMP");
        if (character) return new InlineType(baseType, first, null, null);
        if (numeric) return new InlineType(baseType, null, first, second);
        if (temporal) return new InlineType(baseType, null, first, null);
        return null;
    }

    private static LengthSemantics inlineLengthSemantics(String normalized) {
        if (normalized.matches(".*\\(\\d+\\s+CHAR\\)$")) return LengthSemantics.CHAR;
        if (normalized.matches(".*\\(\\d+\\s+BYTE\\)$")) return LengthSemantics.BYTE;
        return LengthSemantics.DEFAULT;
    }

    private static boolean isCharacterType(String name) {
        return Set.of("VARCHAR", "VARCHAR2", "NVARCHAR", "NVARCHAR2", "CHAR", "NCHAR")
                .contains(name);
    }

    private static boolean isNumericType(String name) {
        return Set.of("NUMBER", "NUMERIC", "DECIMAL", "INTEGER", "INT", "SMALLINT", "BIGINT", "FLOAT")
                .contains(name);
    }

    private static boolean isTemporalType(String name) {
        return Set.of("TIMESTAMP", "TIMESTAMP_WITH_TIME_ZONE", "TIMESTAMP_WITH_LOCAL_TIME_ZONE")
                .contains(name);
    }

    private static LengthSemantics lengthSemantics(Map<String, String> tags) {
        String explicitValue = firstNonBlank(
                tag(tags, "lengthSemantics"), tag(tags, "charSemantics"), tag(tags, "lengthType"));
        String value = firstNonBlank(
                explicitValue, styleExValue(tag(tags, "styleex"), "LengthType"))
                .toUpperCase(Locale.ROOT);
        if (value.contains("CHAR")) return LengthSemantics.CHAR;
        if (value.contains("BYTE")) return LengthSemantics.BYTE;
        return LengthSemantics.DEFAULT;
    }

    private static SortDirection parseSortDirection(Map<String, String> tags) {
        String value = firstNonBlank(
                tag(tags, "direction"), tag(tags, "sort"), tag(tags, "order"), tag(tags, "styleex"))
                .toUpperCase(Locale.ROOT);
        return value.contains("DESC") ? SortDirection.DESC : SortDirection.ASC;
    }

    private static ReferentialAction referentialAction(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT)
                .replace('-', '_').replace(' ', '_');
        return switch (normalized) {
            case "CASCADE" -> ReferentialAction.CASCADE;
            case "RESTRICT" -> ReferentialAction.RESTRICT;
            case "SET_NULL", "SETNULL" -> ReferentialAction.SET_NULL;
            case "SET_DEFAULT", "SETDEFAULT" -> ReferentialAction.SET_DEFAULT;
            default -> ReferentialAction.NO_ACTION;
        };
    }

    private static String propertyAction(Map<String, String> tags, String action) {
        String property = tag(tags, "property");
        if (property.isBlank()) return "";
        Matcher matcher = Pattern.compile("(?i)" + Pattern.quote(action)
                + "\\s+([^=;]+)\\s*=\\s*1").matcher(property);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static List<Identifier> identifiers(List<EaParameter> parameters) {
        return parameters.stream().map(EaParameter::name).map(Identifier::of).toList();
    }

    private static List<Element> findTableClasses(
            Document document, EaExtensionIndex extensionIndex) {
        List<Element> result = new ArrayList<>();
        for (Element element : elements(document, "Class")) {
            if (isStereotype(element, "table", extensionIndex)) result.add(element);
        }
        for (Element element : elements(document, "packagedElement")) {
            if (!isXmiType(element, "Class")) continue;
            if (isStereotype(element, "table", extensionIndex)) result.add(element);
        }
        return List.copyOf(result);
    }

    private static List<Element> associationElements(Document document) {
        List<Element> result = new ArrayList<>(elements(document, "Association"));
        for (Element element : elements(document, "packagedElement")) {
            if (isXmiType(element, "Association")) result.add(element);
        }
        return List.copyOf(result);
    }

    private static List<Element> elements(Document document, String localName) {
        List<Element> result = new ArrayList<>();
        NodeList nodes = document.getElementsByTagNameNS("*", localName);
        if (nodes.getLength() == 0) nodes = document.getElementsByTagName(localName);
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element element) result.add(element);
        }
        return result;
    }

    /** Returns descendants under the same classifier/association, excluding nested classes. */
    private static List<Element> directDescendants(Element owner, String localName) {
        List<Element> result = new ArrayList<>();
        collectDirectDescendants(owner, owner, localName, result);
        return result;
    }

    private static void collectDirectDescendants(
            Element root, Element current, String localName, List<Element> result) {
        NodeList children = current.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element child)) continue;
            if (child != root && ("Class".equals(localName(child))
                    || ("packagedElement".equals(localName(child)) && isXmiType(child, "Class")))) {
                continue;
            }
            if (localName.equals(localName(child))) result.add(child);
            else collectDirectDescendants(root, child, localName, result);
        }
    }

    private static List<Element> classifierMembers(
            Element owner, String legacyLocalName, String xmi21LocalName, String xmi21Type) {
        List<Element> result = new ArrayList<>(directDescendants(owner, legacyLocalName));
        for (Element child : childElements(owner)) {
            if (xmi21LocalName.equals(localName(child)) && isXmiType(child, xmi21Type)) {
                result.add(child);
            }
        }
        return List.copyOf(result);
    }

    private static List<Element> childElements(Element owner) {
        List<Element> result = new ArrayList<>();
        NodeList children = owner.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element element) result.add(element);
        }
        return result;
    }

    private static Element directChild(Element owner, String wantedLocalName) {
        if (owner == null) return null;
        for (Element child : childElements(owner)) {
            if (wantedLocalName.equals(localName(child))) return child;
        }
        return null;
    }

    private static Map<String, String> taggedValues(Element owner) {
        return taggedValues(owner, EaExtensionIndex.empty());
    }

    private static Map<String, String> taggedValues(
            Element owner, EaExtensionIndex extensionIndex) {
        Map<String, String> result = new LinkedHashMap<>();

        // Native EA XMI 1.x tagged values.
        for (Element container : childElements(owner)) {
            if (!"ModelElement.taggedValue".equals(localName(container))) continue;
            for (Element element : childElements(container)) {
                if (!"TaggedValue".equals(localName(element))) continue;
                String key = attribute(element, "tag");
                if (!key.isBlank()) {
                    result.putIfAbsent(key.toUpperCase(Locale.ROOT), attribute(element, "value"));
                }
            }
        }

        // Native EA XMI 2.1 keeps physical metadata in xmi:Extension nodes that
        // reference the core UML element by xmi:idref.
        Element extension = extensionIndex.nodeFor(owner);
        if (extension != null) {
            addExtensionMetadata(result, extension);
        }

        // UML 2.1 comments carry descriptions in the core model.
        for (Element child : childElements(owner)) {
            if (!"ownedComment".equals(localName(child))) continue;
            String body = firstNonBlank(attribute(child, "body"), child.getTextContent());
            if (!body.isBlank()) result.putIfAbsent("DOCUMENTATION", body.trim());
        }

        // Core UML multiplicity is also explicit evidence for nullability.
        Element lowerValue = directChild(owner, "lowerValue");
        if (lowerValue != null) {
            String value = attribute(lowerValue, "value");
            if (!value.isBlank()) result.putIfAbsent("LOWERBOUND", value);
        }
        Element upperValue = directChild(owner, "upperValue");
        if (upperValue != null) {
            String value = attribute(upperValue, "value");
            if (!value.isBlank()) result.putIfAbsent("UPPERBOUND", value);
        }
        Element defaultValue = directChild(owner, "defaultValue");
        if (defaultValue != null) {
            String value = firstNonBlank(
                    attribute(defaultValue, "value"), attribute(defaultValue, "body"),
                    defaultValue.getTextContent());
            if (!value.isBlank()) result.putIfAbsent("DEFAULT", value.trim());
        }

        return Map.copyOf(result);
    }

    private static void addExtensionMetadata(Map<String, String> result, Element extension) {
        for (Element child : childElements(extension)) {
            String childName = localName(child);
            switch (childName) {
                case "tags" -> {
                    for (Element tagElement : childElements(child)) {
                        if (!"tag".equals(localName(tagElement))) continue;
                        String key = attribute(tagElement, "name");
                        if (!key.isBlank()) {
                            result.putIfAbsent(
                                    key.toUpperCase(Locale.ROOT), attribute(tagElement, "value"));
                        }
                    }
                }
                case "properties" -> copyAttributesAsTags(result, child);
                case "stereotype" -> {
                    String value = attribute(child, "stereotype");
                    if (!value.isBlank()) result.putIfAbsent("STEREOTYPE", value);
                }
                case "documentation" -> {
                    String value = firstNonBlank(attribute(child, "value"), child.getTextContent());
                    if (!value.isBlank()) result.putIfAbsent("DOCUMENTATION", value.trim());
                }
                case "containment" -> {
                    String value = attribute(child, "position");
                    if (!value.isBlank()) result.putIfAbsent("POSITION", value);
                }
                case "bounds" -> {
                    String lower = attribute(child, "lower");
                    String upper = attribute(child, "upper");
                    if (!lower.isBlank()) result.putIfAbsent("LOWERBOUND", lower);
                    if (!upper.isBlank()) result.putIfAbsent("UPPERBOUND", upper);
                }
                case "coords" -> {
                    String scale = attribute(child, "scale");
                    if (!scale.isBlank()) result.putIfAbsent("SCALE", scale);
                }
                case "styleex" -> {
                    String value = attribute(child, "value");
                    if (!value.isBlank()) result.putIfAbsent("STYLEEX", value);
                }
                case "extendedProperties" -> {
                    String packageName = attribute(child, "package_name");
                    if (!packageName.isBlank()) result.putIfAbsent("PACKAGE_NAME", packageName);
                }
                case "initial" -> {
                    String value = firstNonBlank(attribute(child, "value"), child.getTextContent());
                    if (!value.isBlank()) result.putIfAbsent("DEFAULT", value.trim());
                }
                default -> { }
            }
        }
    }

    private static void copyAttributesAsTags(Map<String, String> result, Element element) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            String key = firstNonBlank(attribute.getLocalName(), attribute.getNodeName());
            if (!key.isBlank() && attribute.getNodeValue() != null && !attribute.getNodeValue().isBlank()) {
                result.putIfAbsent(key.toUpperCase(Locale.ROOT), attribute.getNodeValue());
            }
        }
    }

    private static String tag(Map<String, String> tags, String name) {
        return tags.getOrDefault(name.toUpperCase(Locale.ROOT), "");
    }

    private static boolean isStereotype(Element element, String expected) {
        return isStereotype(element, expected, EaExtensionIndex.empty());
    }

    private static boolean isStereotype(
            Element element, String expected, EaExtensionIndex extensionIndex) {
        String normalized = normalizedStereotype(element, extensionIndex);
        return normalized.equals(expected.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""));
    }

    private static String normalizedStereotype(Element element) {
        return normalizedStereotype(element, EaExtensionIndex.empty());
    }

    private static String normalizedStereotype(
            Element element, EaExtensionIndex extensionIndex) {
        for (Element container : childElements(element)) {
            if (!"ModelElement.stereotype".equals(localName(container))) continue;
            for (Element stereotype : childElements(container)) {
                if (!"Stereotype".equals(localName(stereotype))) continue;
                String value = attribute(stereotype, "name");
                if (!value.isBlank()) {
                    return value.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
                }
            }
        }
        String tagged = tag(taggedValues(element, extensionIndex), "stereotype");
        if (!tagged.isBlank()) {
            return tagged.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        }
        return attribute(element, "stereotype")
                .toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private static String findExplicitSchema(Element element) {
        return findExplicitSchema(element, EaExtensionIndex.empty());
    }

    private static String findExplicitSchema(
            Element element, EaExtensionIndex extensionIndex) {
        Element current = element;
        while (current != null) {
            String schema = schemaFromTags(taggedValues(current, extensionIndex));
            if (!schema.isBlank()) return schema;
            current = parentElement(current);
        }
        return "";
    }

    private static String schemaFromTags(Map<String, String> tags) {
        for (String name : SCHEMA_TAGS) {
            String value = tag(tags, name);
            if (!value.isBlank() && !looksLikeEaModelReference(value)) return value;
        }
        return "";
    }

    /**
     * EA uses the generic {@code owner} tagged value for internal model-element
     * references as well as, in some exports, for a physical database owner.
     * Internal references must never be interpreted as schema names.
     */
    private static boolean looksLikeEaModelReference(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        return normalized.startsWith("EAID_")
                || normalized.startsWith("EAPK_")
                || normalized.matches("\\{?[0-9A-F]{8}(?:-[0-9A-F]{4}){3}-[0-9A-F]{12}\\}?");
    }

    private static Element parentElement(Node node) {
        Node parent = node == null ? null : node.getParentNode();
        return parent instanceof Element element ? element : null;
    }

    private static String initialValue(Element attribute, Map<String, String> tags) {
        for (Element expression : directDescendants(attribute, "Expression")) {
            String value = firstNonBlank(
                    attribute(expression, "body"), attribute(expression, "value"),
                    attribute(expression, "text"), expression.getTextContent());
            if (!value.isBlank()) return value.trim();
        }
        return firstNonBlank(tag(tags, "default"), tag(tags, "defaultValue"), tag(tags, "default_value"));
    }

    private static String exporter(Document document) {
        List<Element> values = elements(document, "XMI.exporter");
        if (!values.isEmpty()) return values.getFirst().getTextContent().trim();
        List<Element> documentation = elements(document, "Documentation");
        for (Element element : documentation) {
            String value = attribute(element, "exporter");
            if (!value.isBlank()) return value.trim();
        }
        return "Enterprise Architect";
    }

    private static String exporterVersion(Document document) {
        List<Element> values = elements(document, "XMI.exporterVersion");
        if (!values.isEmpty()) return values.getFirst().getTextContent().trim();
        List<Element> documentation = elements(document, "Documentation");
        for (Element element : documentation) {
            String value = attribute(element, "exporterVersion");
            if (!value.isBlank()) return value.trim();
        }
        return "";
    }

    private static String xmiDialect(Document document) {
        Element root = document.getDocumentElement();
        String version = firstNonBlank(
                attribute(root, "xmi.version"), attribute(root, "xmi:version"),
                attribute(root, "version"));
        if (version.startsWith("2.")) return "XMI_2_1";
        if (!elements(document, "packagedElement").isEmpty()) return "XMI_2_1";
        return "XMI_1_X";
    }

    private static String operationKey(String tableId, EaOperation operation) {
        return firstNonBlank(tableId, "").toUpperCase(Locale.ROOT) + "|"
                + operation.name().toUpperCase(Locale.ROOT) + "|"
                + operationColumns(operation).stream()
                        .map(column -> column.toUpperCase(Locale.ROOT))
                        .collect(java.util.stream.Collectors.joining(","));
    }

    private static String logicalTableKey(EaTable table) {
        return table.schema().toUpperCase(Locale.ROOT) + "."
                + table.name().toUpperCase(Locale.ROOT);
    }

    private static String styleExValue(String styleEx, String key) {
        if (styleEx == null || styleEx.isBlank()) return "";
        Matcher matcher = Pattern.compile("(?i)(?:^|;)" + Pattern.quote(key) + "=([^;]*)")
                .matcher(styleEx);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static boolean isXmiType(Element element, String expectedLocalType) {
        String value = firstNonBlank(
                attribute(element, "xmi:type"), attribute(element, "type"));
        if (value.isBlank()) return false;
        String normalized = value.contains(":")
                ? value.substring(value.indexOf(':') + 1)
                : value;
        return normalized.equalsIgnoreCase(expectedLocalType);
    }

    private static String xmiId(Element element) {
        return firstNonBlank(
                attribute(element, "xmi.id"), attribute(element, "xmi:id"),
                attributeEndingWith(element, "id"));
    }

    private static String xmiIdRef(Element element) {
        return firstNonBlank(
                attribute(element, "xmi.idref"), attribute(element, "xmi:idref"),
                attributeEndingWith(element, "idref"));
    }

    private static String connectorEndpointName(Element connector, String endpointName) {
        Element endpoint = directChild(connector, endpointName);
        if (endpoint == null) return "";
        Element model = directChild(endpoint, "model");
        return model == null ? "" : attribute(model, "name");
    }

    private static String attribute(Element element, String name) {
        if (element == null) return "";
        if (element.hasAttribute(name)) return element.getAttribute(name);
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            String local = attribute.getLocalName();
            if (name.equals(attribute.getNodeName()) || name.equals(local)) return attribute.getNodeValue();
        }
        return "";
    }

    private static String attributeEndingWith(Element element, String suffix) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            if (attribute.getNodeName().endsWith(suffix)) return attribute.getNodeValue();
        }
        return "";
    }

    private static String localName(Element element) {
        return element.getLocalName() == null ? element.getTagName().replaceFirst("^.*:", "")
                : element.getLocalName();
    }

    private static String sanitizeIdentifier(String value, String fallback) {
        String candidate = firstNonBlank(value, fallback).trim().toUpperCase(Locale.ROOT)
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", "_")
                .replace('-', '_')
                .replace('/', '_')
                .replaceAll("[^A-Z0-9_$#]", "_")
                .replaceAll("^_+|_+$", "");
        if (candidate.isBlank()) return fallback == null ? "" : fallback;
        if (Character.isDigit(candidate.charAt(0))) candidate = "T_" + candidate;
        return candidate;
    }

    private static boolean truthy(String value) {
        return value != null && Set.of("1", "TRUE", "YES", "Y")
                .contains(value.trim().toUpperCase(Locale.ROOT));
    }

    private static int nonNegativeInt(String value, int fallback) {
        try {
            int parsed = Integer.parseInt(firstNonBlank(value, Integer.toString(fallback)).trim());
            return Math.max(parsed, 0);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static Integer nullableNonNegativeInt(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Math.max(Integer.parseInt(value.trim()), 0);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String normalizeDocumentation(String value) {
        if (value == null || value.isBlank()) return "";
        return value
                .replaceAll("(?is)<br\\s*/?>", " ")
                .replaceAll("(?is)<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }


    private static boolean isEaCheckPseudoColumn(
            Element attribute, EaExtensionIndex extensionIndex) {
        Map<String, String> tags = taggedValues(attribute, extensionIndex);
        String rawType = firstNonBlank(tag(tags, "type"), attribute(attribute, "type"));
        if (!"CHECK".equalsIgnoreCase(rawType.trim())) return false;
        String name = sanitizeIdentifier(attribute(attribute, "name"), "").toUpperCase(Locale.ROOT);
        return name.startsWith("CK_") || name.startsWith("CHK_");
    }

    private static boolean looksLikeCheckExpression(String value) {
        if (value == null || value.isBlank()) return false;
        String normalized = " " + value.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ") + " ";
        return ORACLE_REGEXP_LIKE_CHECK.matcher(value.trim()).matches()
                || normalized.contains(" IN ")
                || normalized.contains(" IS ")
                || normalized.contains(" LIKE ")
                || normalized.contains(" BETWEEN ")
                || normalized.contains("=")
                || normalized.contains("<")
                || normalized.contains(">");
    }

    private static String normalizeCheckExpression(String value) {
        if (value == null || value.isBlank()) return "";
        String normalized = value.trim();
        Matcher matcher = CHECK_WRAPPER.matcher(normalized);
        if (matcher.matches()) {
            return matcher.group(1).trim();
        }
        if (normalized.endsWith(";")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        return normalized;
    }

    private static boolean identityInferenceCompatible(DataType dataType) {
        String type = dataType.name().normalized().toUpperCase(Locale.ROOT);
        return switch (type) {
            case "INTEGER", "INT", "SMALLINT", "BIGINT", "TINYINT" -> true;
            case "NUMBER", "NUMERIC", "DECIMAL", "DEC" ->
                    dataType.scale() != null && dataType.scale() == 0;
            default -> false;
        };
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return "";
    }

    private record EaExtensionIndex(Map<String, Element> nodesByModelId) {
        private static EaExtensionIndex empty() {
            return new EaExtensionIndex(Map.of());
        }

        private static EaExtensionIndex from(Document document) {
            Map<String, Element> nodes = new LinkedHashMap<>();
            for (Element extension : elements(document, "Extension")) {
                indexExtensionNodes(extension, nodes);
            }
            return new EaExtensionIndex(Map.copyOf(nodes));
        }

        private static void indexExtensionNodes(
                Element current, Map<String, Element> nodesByModelId) {
            String idRef = xmiIdRef(current);
            if (!idRef.isBlank()) nodesByModelId.putIfAbsent(idRef, current);
            for (Element child : childElements(current)) {
                indexExtensionNodes(child, nodesByModelId);
            }
        }

        private Element nodeFor(Element modelElement) {
            if (modelElement == null) return null;
            String id = xmiId(modelElement);
            return id.isBlank() ? null : nodesByModelId.get(id);
        }
    }

    private record PortableEndpoint(String tableName, List<String> columns) { }

    private record PortableLink(PortableEndpoint source, PortableEndpoint target) { }

    private record InlineType(String baseType, Integer length, Integer precision, Integer scale) { }

    private enum OperationKind {
        PRIMARY_KEY, FOREIGN_KEY, UNIQUE_KEY, INDEX, UNIQUE_INDEX, CHECK, OTHER
    }

    private record EaTable(
            String xmiId,
            String schema,
            String name,
            String persianName,
            String description,
            List<EaColumn> columns,
            List<EaOperation> operations) { }

    private record EaColumn(
            String name,
            DataType dataType,
            boolean nullable,
            String defaultValue,
            String description,
            boolean identity,
            int position,
            String generatedExpression) { }

    private record EaOperation(
            String name,
            String stereotype,
            List<EaParameter> parameters,
            Map<String, String> tags) { }

    private record EaParameter(String name, int position, SortDirection direction) { }

    private record EaAssociation(
            String associationId,
            String sourceTableId,
            String targetTableId,
            String sourceOperation,
            String targetOperation,
            String sourceTableName,
            String targetTableName,
            List<ColumnPair> columnPairs,
            Map<String, String> tags) { }

    private record AssociationBinding(
            EaTable sourceTable,
            EaOperation operation,
            EaAssociation association,
            boolean recoveredByColumns) { }

    private record ColumnPair(String source, String target) { }
}
