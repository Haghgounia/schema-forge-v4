package com.behsazan.schemaforge.dialect.oracle;

import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.PrimaryKey;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.model.UniqueKey;
import com.behsazan.schemaforge.domain.valueobject.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Fail-closed Oracle preflight for PK/UK columns whose rendered datatype is
 * TIMESTAMP WITH TIME ZONE. Oracle ORA-02329 rejects UNIQUE constraints on TSTZ.
 *
 * <p>Never changes a canonical key into a function-based index automatically:
 * the latter is not a referencable UNIQUE constraint, and the business
 * uniqueness policy must be reviewed first.</p>
 */
public final class OracleTemporalKeyGuard {
    public static final String ISSUE_CODE = "ORACLE-KEY-TSTZ-001";
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "TIMESTAMP(?:\\([0-9]+\\))? WITH TIME ZONE");

    private OracleTemporalKeyGuard() { }

    /** Structured evidence; identical rule powers preflight reporting and the renderer guard. */
    public record Violation(String table, String constraint, String constraintType,
                            String column, String renderedType) {
        public String code() { return ISSUE_CODE; }

        public String message() {
            return ISSUE_CODE + ": " + table + "." + constraint
                    + " has " + constraintType + " column " + column
                    + " of type " + renderedType
                    + "; Oracle ORA-02329 prohibits TIMESTAMP WITH TIME ZONE "
                    + "inside PRIMARY KEY/UNIQUE constraints. "
                    + "Retain source timestamp; review an explicit UTC-normalized key "
                    + "or a non-FK-referencable unique function-based index.";
        }
    }

    /** Enumerates all known Oracle temporal PK/UK violations, without generating any SQL. */
    public static List<Violation> violations(Table table) {
        Objects.requireNonNull(table, "table must not be null");
        OracleDialect dialect = new OracleDialect();
        List<Violation> result = new ArrayList<>();
        if (table.primaryKey().isPresent()) {
            PrimaryKey key = table.primaryKey().orElseThrow();
            collect(table, dialect, key.columns(),
                    key.name() == null ? "UNNAMED_PK" : key.name().value(), "PRIMARY KEY", result);
        }
        for (UniqueKey key : table.uniqueKeys()) {
            collect(table, dialect, key.columns(),
                    key.name() == null ? "UNNAMED_UK" : key.name().value(), "UNIQUE", result);
        }
        return List.copyOf(result);
    }

    /** Returns null if Oracle's TSTZ PK/UK restriction is not violated. */
    public static String tableBlockReason(Table table) {
        List<Violation> findings = violations(table);
        return findings.isEmpty() ? null : findings.getFirst().message();
    }

    private static void collect(Table table, OracleDialect dialect,
                                List<Identifier> keyColumns, String keyName, String keyKind,
                                List<Violation> result) {
        for (Identifier identifier : keyColumns) {
            Column column = table.findColumn(identifier.value()).orElse(null);
            if (column == null) continue; // Canonical missing-column validation handles this.
            String rendered = dialect.sqlType(column).toUpperCase(Locale.ROOT)
                    .trim().replaceAll("\\s+", " ");
            if (UNSUPPORTED.matcher(rendered).matches()) {
                result.add(new Violation(table.qualifiedName().toString(), keyName,
                        keyKind, identifier.value(), rendered));
            }
        }
    }
}
