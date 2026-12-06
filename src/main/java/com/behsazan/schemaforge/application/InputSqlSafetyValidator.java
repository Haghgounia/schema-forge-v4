package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.dialect.Dialect;
import com.behsazan.schemaforge.dialect.DialectFeature;
import com.behsazan.schemaforge.domain.model.CheckConstraint;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Index;
import com.behsazan.schemaforge.domain.model.IndexColumn;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.generation.security.GrantSqlPolicy;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import com.behsazan.schemaforge.validation.constraint.CheckConstraintReferenceAnalyzer;
import com.behsazan.schemaforge.validation.constraint.JsonCheckPredicate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Defense-in-depth, source-independent SQL safety preflight for all seven DBMS.
 * Only strong, provable blockers are emitted. This is not a full SQL grammar parser
 * and does not certify execution against a live DBMS.
 */
public final class InputSqlSafetyValidator {
    public List<ValidationIssue> validate(DatabasePlatform platform, Dialect dialect, DatabaseSchema schema) {
        Objects.requireNonNull(platform, "platform");
        Objects.requireNonNull(dialect, "dialect");
        Objects.requireNonNull(schema, "schema");
        List<ValidationIssue> issues = new ArrayList<>();
        for (Table table : schema.tables()) {
            for (ValidationIssue issue : validateTable(platform, dialect, table)) {
                issues.add(new ValidationIssue(issue.severity(), issue.code(), issue.path(),
                        "[" + platform.commandLineName() + "] " + issue.message()));
            }
        }
        return List.copyOf(issues);
    }

    public List<ValidationIssue> validateTable(DatabasePlatform platform, Dialect dialect, Table table) {
        Objects.requireNonNull(platform, "platform");
        Objects.requireNonNull(dialect, "dialect");
        Objects.requireNonNull(table, "table");
        String base = "tables." + table.qualifiedName().name().value();
        List<ValidationIssue> issues = new ArrayList<>();
        for (CheckConstraint check : table.checkConstraints()) {
            String name = check.name() == null ? "UNNAMED_CHECK" : check.name().value();
            String path = base + ".checks." + name;
            String unsafe = unsafeExpressionReason(check.expression());
            if (unsafe != null) {
                issues.add(error("CHECK_SQL_FRAGMENT_UNSAFE", path,
                        unsafe + " Source expression: " + evidence(check.expression())));
                continue;
            }
            Set<String> unknown = CheckConstraintReferenceAnalyzer.unknownColumns(table, check.expression());
            if (!unknown.isEmpty()) {
                issues.add(error("CHECK_UNKNOWN_COLUMN", path,
                        "CHECK references nonexistent column(s): " + String.join(",", unknown)
                                + ". Source expression: " + evidence(check.expression())
                                + ". Correct the source before deployment."));
            }
            if (JsonCheckPredicate.containsJsonPredicate(check.expression())) {
                try {
                    if (JsonCheckPredicate.render(dialect, check.expression()).isEmpty()) {
                        issues.add(error("CHECK_JSON_DIALECT_UNSUPPORTED", path,
                                "CHECK has no verified JSON predicate mapping for "
                                        + platform.commandLineName() + ". Preserve source; DBA review required."));
                    }
                } catch (IllegalArgumentException | UnsupportedOperationException exception) {
                    issues.add(error("CHECK_JSON_DIALECT_UNSUPPORTED", path,
                            "CHECK JSON expression rejected by target dialect; DBA review required."));
                }
            }
        }
        for (Column column : table.columns()) {
            String path = base + ".columns." + column.name().value();
            if (column.defaultValue().isPresent()) {
                String unsafe = unsafeExpressionReason(column.defaultValue().expression());
                if (unsafe != null) {
                    issues.add(error("DEFAULT_SQL_FRAGMENT_UNSAFE", path,
                            unsafe + " Source value: " + evidence(column.defaultValue().expression())));
                }
            }
            if (column.generated() && column.generatedExpression() != null) {
                String unsafe = unsafeExpressionReason(column.generatedExpression());
                if (unsafe != null) {
                    issues.add(error("GENERATED_SQL_FRAGMENT_UNSAFE", path,
                            unsafe + " Source expression: " + evidence(column.generatedExpression())));
                }
            }
        }
        for (Index index : table.indexes()) {
            String indexName = index.name() == null ? "UNNAMED_INDEX" : index.name().value();
            String path = base + ".indexes." + indexName;
            for (IndexColumn key : index.columns()) {
                if (!key.expressionBased()) continue;
                String unsafe = unsafeExpressionReason(key.expression());
                if (unsafe != null) {
                    issues.add(error("INDEX_SQL_FRAGMENT_UNSAFE", path,
                            unsafe + " Source expression: " + evidence(key.expression())));
                }
            }
            if (index.predicate() != null) {
                String unsafe = unsafeExpressionReason(index.predicate());
                if (unsafe != null) {
                    issues.add(error("INDEX_PREDICATE_UNSAFE", path,
                            unsafe + " Source predicate: " + evidence(index.predicate())));
                }
            }
        }
        String grants = table.physicalOptions().get("GRANTS");
        if (grants != null && !grants.isBlank()) {
            if (!dialect.supports(DialectFeature.GRANT)) {
                issues.add(error("GRANTS_DIALECT_UNSUPPORTED", base + ".physical.GRANTS",
                        "The target DBMS does not support this GRANT renderer; do not drop grants silently."));
            } else {
                try {
                    GrantSqlPolicy.parse(grants);
                } catch (IllegalArgumentException exception) {
                    issues.add(error("GRANTS_OPTION_UNSAFE", base + ".physical.GRANTS",
                            "GRANTS source option is outside the approved SQL privilege/principal grammar."));
                }
            }
        }
        String dialectBlocker = EaDialectExpressionGuard.tableBlockReason(platform, table);
        if (dialectBlocker != null) {
            issues.add(error("EXPRESSION_DIALECT_UNSUPPORTED", base,
                    dialectBlocker));
        }
        return List.copyOf(issues);
    }

    public static ValidationReport merge(ValidationReport previous, List<ValidationIssue> extra) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (previous != null) issues.addAll(previous.issues());
        if (extra != null) issues.addAll(extra);
        return new ValidationReport(
                issues.stream().noneMatch(issue -> "ERROR".equalsIgnoreCase(issue.severity())), issues);
    }

    /** Fail closed for obvious script breakers outside quoted SQL literals/identifiers. */
    static String unsafeExpressionReason(String expression) {
        if (expression == null || expression.isBlank()) return "Expression is blank.";
        boolean single = false;
        boolean quotedIdentifier = false;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            char next = i + 1 < expression.length() ? expression.charAt(i + 1) : '\0';
            if (Character.isISOControl(c) && c != '\t' && c != '\n' && c != '\r') {
                return "Control character in SQL expression.";
            }
            if (single) {
                if (c == '\'' && next == '\'') { i++; continue; }
                if (c == '\'') single = false;
                continue;
            }
            if (quotedIdentifier) {
                if (c == '"' && next == '"') { i++; continue; }
                if (c == '"') quotedIdentifier = false;
                continue;
            }
            if (c == '\'') { single = true; continue; }
            if (c == '"') { quotedIdentifier = true; continue; }
            if (c == ';') return "SQL statement terminator in expression; source requires review.";
            if (c == '-' && next == '-') return "SQL line-comment delimiter in expression; source requires review.";
            if (c == '/' && next == '*') return "SQL block-comment delimiter in expression; source requires review.";
            if (c == '*' && next == '/') return "SQL block-comment end in expression; source requires review.";
        }
        if (single || quotedIdentifier) return "Unterminated SQL quoted value or identifier.";
        return null;
    }

    private static String evidence(String raw) {
        if (raw == null) return "[NULL]";
        String safe = raw.replace('\r', ' ').replace('\n', ' ')
                .replace((char) 0x2028, ' ').replace((char) 0x2029, ' ')
                .replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (safe.matches("(?i).*\\b(?:password|secret|credential|private.key)\\b.*")) {
            return "[REDACTED]";
        }
        return safe.length() <= 180 ? safe : safe.substring(0, 180) + " [TRUNCATED]";
    }

    private static ValidationIssue error(String code, String path, String reason) {
        return new ValidationIssue("ERROR", code, path, reason);
    }
}
