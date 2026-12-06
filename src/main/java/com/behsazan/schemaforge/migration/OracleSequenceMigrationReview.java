package com.behsazan.schemaforge.migration;

import com.behsazan.schemaforge.application.DatabasePlatform;
import com.behsazan.schemaforge.dialect.Dialect;
import com.behsazan.schemaforge.dialect.PhysicalObjectNamePolicy;
import com.behsazan.schemaforge.dialect.oracle.OracleSequenceBoundPolicy;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.valueobject.QualifiedName;

import java.math.BigInteger;
import java.util.Optional;

/**
 * Review-only Oracle migration guidance for logical identity backed by a
 * named sequence and a column DEFAULT. This class never emits active DDL.
 */
final class OracleSequenceMigrationReview {
    private OracleSequenceMigrationReview() { }

    static void append(StringBuilder sql, TableMigrationPlan plan, ColumnChange change, Dialect dialect,
                       String nl) {
        if (plan.platform() != DatabasePlatform.ORACLE
                || change.kind() != ColumnChangeKind.ALTER_IDENTITY) return;
        Column before = change.before();
        Column desired = change.after();
        if (before == null || desired == null || before.identity() || !desired.identity()
                || hasMeaningfulDefault(before) || desired.defaultValue().isPresent()
                || desired.generated() || !dialect.identityUsesNamedSequence(desired)) return;
        Table table = plan.desiredTable();
        if (table.primaryKey().isEmpty() || table.primaryKey().get().columns().stream()
                .noneMatch(column -> column.normalized().equals(desired.name().normalized()))) return;

        // Avoid proposing a sequence for a non-numeric PK even if a source marked it IDENTITY.
        String sqlType = dialect.sqlType(table, desired).toUpperCase(java.util.Locale.ROOT);
        if (!sqlType.equals("NUMBER") && !sqlType.startsWith("NUMBER(")) return;

        long identityCount = table.columns().stream()
                .filter(column -> column.identity() && !column.generated()
                        && !column.defaultValue().isPresent())
                .count();
        QualifiedName logical = dialect.identitySequenceName(
                table.qualifiedName(), desired, identityCount > 1);
        QualifiedName physical = new QualifiedName(
                logical.schemaName().orElse(null),
                PhysicalObjectNamePolicy.physicalIdentifier(dialect, logical.name()));
        String sequence = qualified(dialect, physical);
        String renderedTable = qualified(dialect, table.qualifiedName());
        String column = dialect.quote(desired.name());
        Optional<BigInteger> bound = OracleSequenceBoundPolicy.positiveMaxValue(dialect, table, desired);
        String maxClause = bound.map(value -> " MAXVALUE " + value).orElse("");

        sql.append("-- [REVIEW][ORACLE-SEQ-DEFAULT-001] Named sequence + column DEFAULT proposal; not executed.")
                .append(nl);
        sql.append("-- HINT: logical IDENTITY here maps to SEQUENCE + DEFAULT, not native Oracle IDENTITY.")
                .append(nl);
        sql.append("-- PRECHECK: confirm that the sequence exists, ownership and INSERT/SELECT privileges.")
                .append(nl);
        sql.append("-- PRECHECK: compare MAX(").append(column).append(") in ")
                .append(renderedTable).append(" with the sequence's actual next generated value.")
                .append(nl);
        sql.append("-- SELECT MAX(").append(column).append(") AS MAX_PK FROM ")
                .append(renderedTable).append(";").append(nl);
        String ownerPredicate = physical.schemaName()
                .map(identifier -> "'" + identifier.value().replace("'", "''") + "'")
                .orElse("SYS_CONTEXT('USERENV','CURRENT_SCHEMA')");
        String sequenceName = physical.name().value().replace("'", "''");
        sql.append("-- SELECT SEQUENCE_OWNER, SEQUENCE_NAME, MIN_VALUE, MAX_VALUE, ")
                .append("LAST_NUMBER, CACHE_SIZE FROM ALL_SEQUENCES WHERE SEQUENCE_OWNER = ")
                .append(ownerPredicate).append(" AND SEQUENCE_NAME = '")
                .append(sequenceName).append("';").append(nl);
        sql.append("-- PRECHECK: check existing triggers and application-side PK generators before enabling DEFAULT.")
                .append(nl);
        sql.append("-- PRECHECK: ALL_SEQUENCES.LAST_NUMBER may reflect a cache boundary, not the last issued value.")
                .append(nl);
        if (bound.isEmpty()) {
            sql.append("-- REVIEW: integral NUMBER precision is unavailable; MAXVALUE cannot be inferred safely.")
                    .append(nl);
        } else if (desired.dataType().precision() != null && desired.dataType().precision() > 28) {
            sql.append("-- REVIEW: Oracle Sequence MAXVALUE is capped at 28 digits although the PK allows more.")
                    .append(nl);
        }
        sql.append("-- ONLY IF SEQUENCE IS ABSENT, after replacing START WITH 1 with a validated unused value:")
                .append(nl);
        sql.append("-- CREATE SEQUENCE ").append(sequence)
                .append(" START WITH 1 INCREMENT BY 1 MINVALUE 1")
                .append(maxClause).append(" NOCACHE NOCYCLE NOORDER;").append(nl);
        if (bound.isPresent()) {
            sql.append("-- ONLY IF EXISTING SEQUENCE MAXVALUE IS INCOMPATIBLE, after DBA review:")
                    .append(nl);
            sql.append("-- ALTER SEQUENCE ").append(sequence)
                    .append(" MAXVALUE ").append(bound.get()).append(" NOCYCLE;").append(nl);
        }
        sql.append("-- ONLY AFTER sequence next value is proven greater than current MAX(PK):").append(nl);
        sql.append("-- ALTER TABLE ").append(renderedTable).append(" MODIFY (")
                .append(column).append(" DEFAULT ").append(sequence).append(".NEXTVAL);").append(nl);
    }


    /**
     * Oracle ALL_TAB_COLS.DATA_DEFAULT can contain the literal expression NULL
     * for a primary-key column whose effective default is absent. SchemaDiffEngine
     * already normalizes NULL (including parenthesized forms) to no default.
     * Apply the same semantic rule here; do not suppress a safe review proposal
     * merely because DefaultValue.isPresent() sees the text "NULL".
     *
     * A real default expression (including a sequence NEXTVAL) still blocks
     * this proposal until explicitly reviewed by the DBA.
     */
    private static boolean hasMeaningfulDefault(Column column) {
        if (!column.defaultValue().isPresent()) return false;
        return !"NULL".equals(SchemaDiffEngine.normalizeExpression(
                column.defaultValue().expression()));
    }

    private static String qualified(Dialect dialect, QualifiedName name) {
        String local = dialect.quote(name.name());
        return name.schemaName().map(schema -> dialect.quote(schema) + "." + local).orElse(local);
    }
}
