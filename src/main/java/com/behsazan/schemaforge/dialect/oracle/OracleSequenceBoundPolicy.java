package com.behsazan.schemaforge.dialect.oracle;

import com.behsazan.schemaforge.dialect.Dialect;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.Table;

import java.math.BigInteger;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Oracle sequence ceiling for a positive, integral NUMBER(p[,0]) consumer.
 *
 * <p>Oracle sequences cannot have a positive MAXVALUE longer than 28 decimal
 * digits. The bound is derived from the rendered Oracle datatype, not a
 * canonical alias or a Java long (NUMBER(19,0) already exceeds Long.MAX_VALUE).</p>
 *
 * <p>No ceiling is inferred when precision or integral scale is unknown.
 * Explicit sequence definitions remain authoritative.</p>
 */
public final class OracleSequenceBoundPolicy {
    private static final int ORACLE_SEQUENCE_MAX_DIGITS = 28;
    private static final Pattern INTEGRAL_NUMBER =
            Pattern.compile("^NUMBER\\((\\d+)(?:\\s*,\\s*0)?\\)$", Pattern.CASE_INSENSITIVE);

    private OracleSequenceBoundPolicy() { }

    public static Optional<BigInteger> positiveMaxValue(Dialect dialect, Table table, Column column) {
        Objects.requireNonNull(dialect, "dialect");
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(column, "column");
        if (!(dialect instanceof OracleDialect)) return Optional.empty();
        Matcher matcher = INTEGRAL_NUMBER.matcher(dialect.sqlType(table, column).trim());
        if (!matcher.matches()) return Optional.empty();
        int precision = Integer.parseInt(matcher.group(1));
        if (precision < 1) return Optional.empty();
        return Optional.of(BigInteger.TEN.pow(Math.min(precision, ORACLE_SEQUENCE_MAX_DIGITS))
                .subtract(BigInteger.ONE));
    }
}
