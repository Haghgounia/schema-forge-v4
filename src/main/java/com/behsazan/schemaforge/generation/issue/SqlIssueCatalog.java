package com.behsazan.schemaforge.generation.issue;

import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import com.behsazan.schemaforge.specification.validation.ValidationReport;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Merges validator findings and parser recovery findings into one searchable issue catalog. */
public final class SqlIssueCatalog {
    private final List<ValidationIssue> issues;
    private final Map<String, List<ValidationIssue>> issuesByPath;

    private SqlIssueCatalog(List<ValidationIssue> issues) {
        this.issues = issues.stream()
                .sorted(Comparator.comparingInt((ValidationIssue issue) -> severityRank(issue.severity()))
                        .thenComparing(issue -> normalize(issue.path()))
                        .thenComparing(issue -> normalize(issue.code()))
                        .thenComparing(issue -> normalize(issue.message())))
                .toList();
        Map<String, List<ValidationIssue>> grouped = new LinkedHashMap<>();
        for (ValidationIssue issue : this.issues) {
            grouped.computeIfAbsent(normalize(issue.path()), ignored -> new ArrayList<>()).add(issue);
        }
        this.issuesByPath = Map.copyOf(grouped);
    }

    public static SqlIssueCatalog from(DatabaseSchema schema, ValidationReport report) {
        List<ValidationIssue> merged = new ArrayList<>();
        if (report != null) {
            merged.addAll(report.issues());
        }
        addRecoveryIssues(schema, merged);
        return new SqlIssueCatalog(deduplicate(merged));
    }

    public List<ValidationIssue> all() {
        return issues;
    }

    /** Returns issues attached directly to the table itself, excluding column and constraint findings. */
    public List<ValidationIssue> forTable(Table table) {
        String path = "tables." + table.qualifiedName().name().value();
        return issuesByPath.getOrDefault(normalize(path), List.of());
    }

    public List<ValidationIssue> forColumn(Table table, String columnName) {
        String path = "tables." + table.qualifiedName().name().value() + ".columns." + columnName;
        return issuesByPath.getOrDefault(normalize(path), List.of());
    }

    private static void addRecoveryIssues(DatabaseSchema schema, List<ValidationIssue> target) {
        String rawWarnings = metadata(schema.metadata(), "recovery.warnings");
        if (rawWarnings == null || rawWarnings.isBlank()) {
            return;
        }
        for (String warning : rawWarnings.lines().filter(line -> !line.isBlank()).toList()) {
            if (warning.startsWith("DUPLICATE_COLUMN|")) {
                Map<String, String> values = parseWarning(warning);
                String column = values.getOrDefault("name", "UNKNOWN");
                String path = resolveColumnPath(schema, column);
                String message = "Duplicate column definition; first Word row "
                        + values.getOrDefault("firstRow", "?")
                        + ", duplicate Word row " + values.getOrDefault("duplicateRow", "?")
                        + ". First definition remains executable. Duplicate definition: "
                        + values.getOrDefault("definition", column);
                target.add(new ValidationIssue("WARNING", "DUPLICATE_COLUMN", path, message));
            } else if (warning.startsWith("COLUMN_DATATYPE_MISSING|")) {
                Map<String, String> values = parseWarning(warning);
                String column = values.getOrDefault("name", "UNKNOWN");
                String path = resolveColumnPath(schema, column);
                String message = "Data type is missing for column " + column
                        + " in Word row " + values.getOrDefault("row", "?") + ".";
                target.add(new ValidationIssue("WARNING", "COLUMN_DATATYPE_MISSING", path, message));
            } else if (warning.startsWith("COLUMN_DESCRIPTION_MISSING|")) {
                Map<String, String> values = parseWarning(warning);
                String column = values.getOrDefault("name", "UNKNOWN");
                String path = resolveColumnPath(schema, column);
                String message = "Persian column name/description is missing for column " + column
                        + " in Word row " + values.getOrDefault("row", "?") + ".";
                target.add(new ValidationIssue("WARNING", "COLUMN_DESCRIPTION_MISSING", path, message));
            } else if (warning.startsWith("LEGACY_DEFAULT_DROPPED|")) {
                Map<String, String> values = parseWarning(warning);
                String column = values.getOrDefault("column", "UNKNOWN");
                String path = resolveColumnPath(schema, column);
                String message = "Legacy default was dropped because it could not be normalized safely"
                        + "; raw=" + values.getOrDefault("raw", "")
                        + "; reason=" + values.getOrDefault("reason", "UNKNOWN") + ".";
                target.add(new ValidationIssue("WARNING", "LEGACY_DEFAULT_DROPPED", path, message));
            } else if (warning.startsWith("LEGACY_DEFAULT_NORMALIZED|")) {
                Map<String, String> values = parseWarning(warning);
                String column = values.getOrDefault("column", "UNKNOWN");
                String path = resolveColumnPath(schema, column);
                String message = "Legacy default was normalized from source evidence"
                        + "; raw=" + values.getOrDefault("raw", "")
                        + "; normalized=" + values.getOrDefault("normalized", "")
                        + "; reason=" + values.getOrDefault("reason", "UNKNOWN") + ".";
                target.add(new ValidationIssue("INFO", "LEGACY_DEFAULT_NORMALIZED", path, message));
            } else if (warning.startsWith("EA_DUPLICATE_UNIQUE_KEY_COLLAPSED|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String path = "tables." + table + ".uniqueKeys."
                        + values.getOrDefault("kept", "UNKNOWN");
                target.add(new ValidationIssue("WARNING", "EA_DUPLICATE_UNIQUE_KEY_COLLAPSED", path,
                        "Equivalent Enterprise Architect UNIQUE operations on the same columns "
                                + "were safely collapsed to a single physical constraint; kept="
                                + values.getOrDefault("kept", "") + "; duplicate="
                                + values.getOrDefault("duplicate", "") + "; columns="
                                + values.getOrDefault("columns", "") + "."));
            } else if (warning.startsWith("EA_FK_TARGET_KEY_MAPPING_RECOVERED|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String foreignKey = values.getOrDefault("foreignKey", "UNKNOWN");
                target.add(new ValidationIssue("WARNING", "EA_FK_TARGET_KEY_MAPPING_RECOVERED",
                        "tables." + table + ".foreignKeys." + foreignKey,
                        "EA target operation disagreed with explicit association target columns. "
                                + "The columns resolve to a declared target PK/UK, so the explicit "
                                + "mapping was used; target=" + values.getOrDefault("target", "")
                                + "; declaredTargetKey=" + values.getOrDefault("declaredTargetKey", "")
                                + "; matchedKey=" + values.getOrDefault("matchedKey", "") + "."));
            } else if (warning.startsWith("EA_FK_TARGET_KEY_MAPPING_CONFLICT|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String foreignKey = values.getOrDefault("foreignKey", "UNKNOWN");
                target.add(new ValidationIssue("ERROR", "EA_FK_TARGET_KEY_MAPPING_CONFLICT",
                        "tables." + table + ".foreignKeys." + foreignKey,
                        "EA explicit FK target mapping conflicts with the declared target operation "
                                + "and does not resolve to a target PK/UK. The physical FK was omitted; target="
                                + values.getOrDefault("target", "") + "."));
            } else if (warning.startsWith("EA_FK_OPERATION_GUID_REUSED|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                target.add(new ValidationIssue("WARNING", "EA_FK_OPERATION_GUID_REUSED",
                        "tables." + table + ".foreignKeys",
                        "Distinct EA FK operations reuse one ea_guid; source identity must be corrected in EA, "
                                + "not rewritten silently. eaGuid=" + values.getOrDefault("eaGuid", "")
                                + "; foreignKeys=" + values.getOrDefault("foreignKeys", "") + "."));
            } else if (warning.startsWith("EA_FK_ASSOCIATION_CONFLICT|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String foreignKey = values.getOrDefault("foreignKey", "UNKNOWN");
                String path = "tables." + table + ".foreignKeys." + foreignKey;
                String message = "Enterprise Architect contains multiple distinct FK associations for one FK operation; "
                        + "SchemaForge did not guess a winner and omitted this ambiguous physical FK. "
                        + "associationCount=" + values.getOrDefault("associationCount", "?")
                        + "; associations=" + values.getOrDefault("associations", "") + ".";
                target.add(new ValidationIssue("ERROR", "EA_FK_ASSOCIATION_CONFLICT", path, message));
            } else if (warning.startsWith("EA_FK_ASSOCIATION_STRUCTURAL_MATCH_AMBIGUOUS|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String path = "tables." + table + ".foreignKeys";
                String message = "Enterprise Architect FK association could match more than one FK operation; "
                        + "SchemaForge left it unresolved. candidates="
                        + values.getOrDefault("candidates", "") + ".";
                target.add(new ValidationIssue("ERROR", "EA_FK_ASSOCIATION_STRUCTURAL_MATCH_AMBIGUOUS", path, message));
            } else if (warning.startsWith("EA_FK_ASSOCIATION_NOT_FOUND|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String foreignKey = values.getOrDefault("foreignKey", "UNKNOWN");
                String path = "tables." + table + ".foreignKeys." + foreignKey;
                target.add(new ValidationIssue("ERROR", "EA_FK_ASSOCIATION_NOT_FOUND", path,
                        "Enterprise Architect FK operation has no unambiguous association; physical FK was omitted."));
            } else if (warning.startsWith("EA_FK_COLUMNS_UNRESOLVED|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String foreignKey = values.getOrDefault("foreignKey", "UNKNOWN");
                String path = "tables." + table + ".foreignKeys." + foreignKey;
                target.add(new ValidationIssue("ERROR", "EA_FK_COLUMNS_UNRESOLVED", path,
                        "Enterprise Architect FK columns could not be resolved safely; physical FK was omitted."));
            } else if (warning.startsWith("EA_FK_SOURCE_NAME_COLLISION_RECOVERED|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String foreignKey = values.getOrDefault("foreignKey", "UNKNOWN");
                String path = "tables." + table + ".foreignKeys." + foreignKey;
                target.add(new ValidationIssue("WARNING", "EA_FK_SOURCE_NAME_COLLISION_RECOVERED", path,
                        "Multiple EA FK operations share a truncated source name; this FK was "
                                + "recovered by its exact source-column mapping without guessing. "
                                + "columns=" + values.getOrDefault("columns", "")
                                + "; target=" + values.getOrDefault("target", "")
                                + "; associationId=" + values.getOrDefault("associationId", "") + "."));
            } else if (warning.startsWith("EA_FK_ASSOCIATION_OPERATION_MISMATCH_RECOVERED|")) {
                Map<String, String> values = parseWarning(warning);
                String table = values.getOrDefault("table", "UNKNOWN");
                String foreignKey = values.getOrDefault("foreignKey", "UNKNOWN");
                String path = "tables." + table + ".foreignKeys." + foreignKey;
                target.add(new ValidationIssue("WARNING", "EA_FK_ASSOCIATION_OPERATION_MISMATCH_RECOVERED", path,
                        "Enterprise Architect FK association role name differed from the FK operation, but an exact "
                                + "source-column match recovered the association without guessing."));
            }
        }
    }

    private static String resolveColumnPath(DatabaseSchema schema, String columnName) {
        List<Table> matches = schema.tables().stream()
                .filter(table -> table.columns().stream()
                        .anyMatch(column -> column.name().normalized().equalsIgnoreCase(columnName)))
                .toList();
        if (matches.size() == 1) {
            return "tables." + matches.get(0).qualifiedName().name().value() + ".columns." + columnName;
        }
        return "columns." + columnName;
    }

    private static List<ValidationIssue> deduplicate(List<ValidationIssue> source) {
        Map<String, ValidationIssue> unique = new LinkedHashMap<>();
        for (ValidationIssue issue : source) {
            if (issue == null) continue;
            String key = normalize(issue.severity()) + "|" + normalize(issue.code()) + "|"
                    + normalize(issue.path()) + "|" + normalize(issue.message());
            unique.putIfAbsent(key, issue);
        }
        return new ArrayList<>(unique.values());
    }

    private static Map<String, String> parseWarning(String warning) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String part : warning.split("\\|")) {
            int separator = part.indexOf('=');
            if (separator > 0) {
                values.put(part.substring(0, separator), part.substring(separator + 1));
            }
        }
        return values;
    }

    private static String metadata(Map<String, String> metadata, String key) {
        return metadata.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(key))
                .map(Map.Entry::getValue)
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .orElse(null);
    }

    private static int severityRank(String severity) {
        return switch (normalize(severity)) {
            case "ERROR" -> 0;
            case "WARNING" -> 1;
            case "INFO" -> 2;
            default -> 3;
        };
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }
}
