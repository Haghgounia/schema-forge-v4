package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.dialect.PortableRegexLikeAdapter;
import com.behsazan.schemaforge.domain.model.CheckConstraint;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.dialect.oracle.OracleTemporalKeyGuard;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Conservative pre-render check for source-specific EA CHECK expressions.
 *
 * <p>This class never translates expressions and never removes a source CHECK.
 * Unsupported portability evidence prevents generation of executable output
 * for the affected table/platform, while preserving other independent artifacts.
 * It deliberately does not certify arbitrary SQL expression portability.</p>
 */
final class EaDialectExpressionGuard {
    private static final Pattern REGEXP_LIKE = Pattern.compile("(?i)\\bREGEXP_LIKE\\s*\\(");
    // Fail-closed for known Oracle-only generated expressions. A successful textual
    // DDL render is not evidence that a different DBMS understands Oracle functions.
    private static final Pattern ORACLE_GENERATED_FUNCTION = Pattern.compile(
            "(?i)\\b(?:SYS_EXTRACT_UTC|FROM_TZ|TO_TIMESTAMP_TZ)\\s*\\(");

    private EaDialectExpressionGuard() { }

    static String tableBlockReason(DatabasePlatform platform, Table table) {
        if (platform == DatabasePlatform.ORACLE) {
            String oracleKeyError = OracleTemporalKeyGuard.tableBlockReason(table);
            if (oracleKeyError != null) {
                return "PER_TABLE_DDL_BLOCKED: " + oracleKeyError;
            }
        }
        if (platform != DatabasePlatform.ORACLE) {
            for (Column column : table.columns()) {
                if (!column.generated() || column.generatedExpression() == null) continue;
                if (ORACLE_GENERATED_FUNCTION.matcher(column.generatedExpression()).find()) {
                    return "PER_TABLE_DDL_BLOCKED: EA_GENERATED_EXPRESSION_DIALECT_UNSUPPORTED: "
                            + table.qualifiedName() + "." + column.name().value()
                            + " on " + platform.commandLineName()
                            + ": Oracle-only function in generated expression; no verified dialect mapping";
                }
            }
        }
        for (CheckConstraint check : table.checkConstraints()) {
            String reason = checkBlockReason(platform, check);
            if (reason != null) {
                return "PER_TABLE_DDL_BLOCKED: EA_CHECK_DIALECT_UNSUPPORTED: "
                        + table.qualifiedName() + "." + checkLabel(check)
                        + " on " + platform.commandLineName() + ": " + reason;
            }
        }
        return null;
    }

    /** Returns null only when the present REGEXP_LIKE expression passed the supported guard. */
    static String checkBlockReason(DatabasePlatform platform, CheckConstraint check) {
        if (platform == DatabasePlatform.ORACLE || !REGEXP_LIKE.matcher(check.expression()).find()) {
            return null;
        }
        try {
            PortableRegexLikeAdapter.rewrite(check.expression(), (column, pattern) -> {
                if ((platform == DatabasePlatform.POSTGRESQL || platform == DatabasePlatform.SQLSERVER)
                        && !PortableRegexLikeAdapter.isApprovedAsciiPattern(pattern)) {
                    throw new IllegalArgumentException("unreviewed regular-expression portability pattern");
                }
                return column; // Validation only: never emit this expression as SQL.
            });
        } catch (IllegalArgumentException e) {
            // Includes three-argument Oracle REGEXP_LIKE(..., ..., 'c'/'i'),
            // complex calls, or patterns outside the verified dialect subset.
            return "REGEXP_LIKE expression has no verified lossless mapping; source CHECK retained";
        }
        return null;
    }

    private static String checkLabel(CheckConstraint check) {
        return check.name() == null ? "UNNAMED_CHECK" : check.name().value().toUpperCase(Locale.ROOT);
    }
}
