package com.behsazan.schemaforge.dialect.oracle;

import com.behsazan.schemaforge.dialect.Dialect;
import com.behsazan.schemaforge.dialect.DialectFeature;
import com.behsazan.schemaforge.dialect.NumericMappingStrategy;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.Index;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.domain.valueobject.LengthSemantics;
import com.behsazan.schemaforge.domain.valueobject.QualifiedName;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Oracle-specific type and identifier rendering. */
public final class OracleDialect implements Dialect {
    public static final int MAX_NUMBER_PRECISION = 38;
    public static final int MAX_NUMBER_SCALE = 127;
    public static final int MAX_TIMESTAMP_PRECISION = 9;
    public static final int MAX_VARCHAR2_STANDARD_LENGTH = 4000;
    public static final int MAX_NVARCHAR2_STANDARD_LENGTH = 2000;
    public static final int MAX_CHAR_STANDARD_LENGTH = 2000;
    public static final int MAX_RAW_STANDARD_LENGTH = 2000;
    private final NumericMappingStrategy numericMappingStrategy;

    private static final Set<DialectFeature> FEATURES = Set.of(
            DialectFeature.SEQUENCE,
            DialectFeature.IDENTITY_COLUMN,
            DialectFeature.GENERATED_COLUMN,
            DialectFeature.TABLE_COMMENT,
            DialectFeature.COLUMN_COMMENT,
            DialectFeature.GRANT,
            DialectFeature.EXPRESSION_INDEX,
            DialectFeature.DEFERRABLE_CONSTRAINT);

    public OracleDialect() {
        this(NumericMappingStrategy.SAFE);
    }

    public OracleDialect(NumericMappingStrategy numericMappingStrategy) {
        this.numericMappingStrategy = Objects.requireNonNull(
                numericMappingStrategy, "numericMappingStrategy must not be null");
    }

    @Override
    public NumericMappingStrategy numericMappingStrategy() {
        return numericMappingStrategy;
    }

    @Override
    public Set<DialectFeature> supportedFeatures() {
        return FEATURES;
    }


    @Override
    public void validateTable(Table table) {
        String reason = OracleTemporalKeyGuard.tableBlockReason(table);
        if (reason != null) {
            throw new IllegalArgumentException(reason);
        }
    }

    @Override
    public String sqlType(Column column) {
        Objects.requireNonNull(column, "column must not be null");
        DataType type = column.dataType();
        String name = type.name().normalized();

        String oracleName = switch (name) {
            case "VARCHAR", "VARCHAR2" -> "VARCHAR2";
            case "NVARCHAR", "NVARCHAR2" -> "NVARCHAR2";
            case "NUMERIC", "DECIMAL", "NUMBER" -> "NUMBER";
            case "INT", "INTEGER", "BIGINT", "SMALLINT" -> "NUMBER";
            case "DOUBLE", "DOUBLE PRECISION" -> "BINARY_DOUBLE";
            case "REAL" -> "BINARY_FLOAT";
            case "TIMESTAMP_WITH_TIME_ZONE" -> "TIMESTAMP WITH TIME ZONE";
            case "TIMESTAMP_WITH_LOCAL_TIME_ZONE" -> "TIMESTAMP WITH LOCAL TIME ZONE";
            case "LONG_RAW" -> "LONG RAW";
            case "TINYTEXT", "TEXT", "MEDIUMTEXT", "LONGTEXT" -> "CLOB";
            case "TINYBLOB", "MEDIUMBLOB", "LONGBLOB" -> "BLOB";
            default -> name.toUpperCase(Locale.ROOT);
        };

        if (type.length() != null) {
            String largeObjectType = largeObjectFallback(oracleName, type.length());
            if (largeObjectType != null) {
                return largeObjectType;
            }
            String semantics = renderLengthSemantics(oracleName, type.lengthSemantics());
            return oracleName + "(" + type.length() + semantics + ")";
        }
        if (type.precision() != null) {
            int precision = boundedPrecision(oracleName, type.precision());
            Integer scale = type.scale();
            if (oracleName.equals("NUMBER") && scale != null) {
                scale = Math.min(scale, MAX_NUMBER_SCALE);
            }
            if (oracleName.startsWith("TIMESTAMP")) {
                String suffix = oracleName.substring("TIMESTAMP".length());
                return "TIMESTAMP(" + precision + ")" + suffix;
            }
            if (scale != null) {
                return oracleName + "(" + precision + "," + scale + ")";
            }
            return oracleName + "(" + precision + ")";
        }
        return oracleName;
    }

    private String largeObjectFallback(String oracleName, int length) {
        if (oracleName.equals("VARCHAR2") && length > MAX_VARCHAR2_STANDARD_LENGTH) {
            return "CLOB";
        }
        if (oracleName.equals("NVARCHAR2") && length > MAX_NVARCHAR2_STANDARD_LENGTH) {
            return "NCLOB";
        }
        if (oracleName.equals("CHAR") && length > MAX_CHAR_STANDARD_LENGTH) {
            return "CLOB";
        }
        if (oracleName.equals("NCHAR") && length > MAX_NVARCHAR2_STANDARD_LENGTH) {
            return "NCLOB";
        }
        if (oracleName.equals("RAW") && length > MAX_RAW_STANDARD_LENGTH) {
            return "BLOB";
        }
        return null;
    }

    private int boundedPrecision(String oracleName, int precision) {
        if (oracleName.equals("NUMBER")) {
            if (precision > MAX_NUMBER_PRECISION) {
                throw new IllegalArgumentException(
                        "Oracle NUMBER precision exceeds maximum " + MAX_NUMBER_PRECISION + ": " + precision);
            }
            return precision;
        }
        if (oracleName.startsWith("TIMESTAMP")) {
            return Math.min(precision, MAX_TIMESTAMP_PRECISION);
        }
        return precision;
    }

    private String renderLengthSemantics(String oracleName, LengthSemantics semantics) {
        // National character datatypes have character semantics by definition.
        // Oracle accepts NVARCHAR2(n) / NCHAR(n), never NVARCHAR2(n CHAR).
        if (oracleName.equals("NVARCHAR2") || oracleName.equals("NCHAR")) {
            return "";
        }
        boolean characterType = oracleName.equals("VARCHAR2")
                || oracleName.equals("CHAR");
        if (!characterType) {
            return "";
        }
        return switch (semantics) {
            case BYTE -> " BYTE";
            case CHAR -> " CHAR";
            case DEFAULT -> usesDefaultCharacterSemantics(oracleName) ? " CHAR" : "";
        };
    }

    private boolean usesDefaultCharacterSemantics(String oracleName) {
        return oracleName.equals("VARCHAR2") || oracleName.equals("CHAR");
    }

    @Override
    public java.util.Optional<String> jsonValidityPredicate(String columnReference) {
        return java.util.Optional.of(columnReference + " IS JSON");
    }

    @Override
    public String quote(Identifier identifier) {
        Objects.requireNonNull(identifier, "identifier must not be null");
        return OracleIdentifierPolicy.render(identifier);
    }

    @Override
    public String defaultClause(Column column) {
        Objects.requireNonNull(column, "column must not be null");
        OracleDefaultExpressionPolicy.Decision decision =
                OracleDefaultExpressionPolicy.evaluate(column);
        return decision.accepted() ? " DEFAULT " + decision.expression() : "";
    }

    @Override
    public String generatedColumnClause(Column column) {
        return " AS (" + column.generatedExpression() + ") VIRTUAL";
    }

    @Override
    public boolean identityUsesNamedSequence() {
        return true;
    }

    @Override
    public String sequenceCacheClause(Integer cacheSize) {
        return cacheSize == null || cacheSize == 0 ? " NOCACHE" : " CACHE " + cacheSize;
    }

    @Override
    public String sequenceCycleClause(boolean cycle) {
        return cycle ? " CYCLE" : " NOCYCLE";
    }

    @Override
    public String sequenceTail() {
        return " NOORDER";
    }

    @Override
    public String constraintValidationClause() {
        return " ENABLE";
    }

    @Override
    public String defaultTableTablespace(QualifiedName tableName) {
        return tableName.schemaName()
                .map(schema -> "TS_" + schema.normalized())
                .orElse(null);
    }

    @Override
    public String defaultIndexTablespace(QualifiedName tableName) {
        return tableName.schemaName()
                .map(schema -> "ITS_" + schema.normalized())
                .orElse(null);
    }

    @Override
    public String primaryKeyConstraint(String constraintName, String tableName, String columns,
                                       String qualifiedIndexName, String indexTablespace, boolean deferrable, boolean initiallyDeferred) {
        String nl = System.lineSeparator();
        return "CONSTRAINT " + constraintName + " PRIMARY KEY (" + columns + ")"
                + nl + "USING INDEX (CREATE UNIQUE INDEX " + qualifiedIndexName
                + " ON " + tableName + "(" + columns + ")"
                + indexTablespaceClause(indexTablespace) + ")"
                + deferrabilityClause(deferrable, initiallyDeferred);
    }

    @Override
    public String uniqueConstraint(String constraintName, String tableName, String columns,
                                   String qualifiedIndexName, String indexTablespace, boolean deferrable, boolean initiallyDeferred) {
        String nl = System.lineSeparator();
        return "ALTER TABLE " + tableName
                + " ADD CONSTRAINT " + constraintName + " UNIQUE(" + columns + ")"
                + nl + " USING INDEX (CREATE UNIQUE INDEX " + qualifiedIndexName
                + " ON " + tableName + "(" + columns + ")"
                + indexTablespaceClause(indexTablespace) + ")"
                + deferrabilityClause(deferrable, initiallyDeferred)
                + statementTerminator();
    }

    @Override
    public String primaryKeyConstraintWithPhysical(
            String constraintName, String tableName, String columns,
            String qualifiedIndexName, String indexTablespace, String physicalIndexComment,
            boolean deferrable, boolean initiallyDeferred) {
        String nl = System.lineSeparator();
        return "CONSTRAINT " + constraintName + " PRIMARY KEY (" + columns + ")"
                + nl + "USING INDEX (CREATE UNIQUE INDEX " + qualifiedIndexName
                + " ON " + tableName + "(" + columns + ")"
                + physicalIndexComment
                + indexTablespaceClause(indexTablespace) + ")"
                + deferrabilityClause(deferrable, initiallyDeferred);
    }

    @Override
    public String uniqueConstraintWithPhysical(
            String constraintName, String tableName, String columns,
            String qualifiedIndexName, String indexTablespace, String physicalIndexComment,
            boolean deferrable, boolean initiallyDeferred) {
        String nl = System.lineSeparator();
        return "ALTER TABLE " + tableName
                + " ADD CONSTRAINT " + constraintName + " UNIQUE(" + columns + ")"
                + nl + " USING INDEX (CREATE UNIQUE INDEX " + qualifiedIndexName
                + " ON " + tableName + "(" + columns + ")"
                + physicalIndexComment
                + indexTablespaceClause(indexTablespace) + ")"
                + deferrabilityClause(deferrable, initiallyDeferred)
                + statementTerminator();
    }


    @Override
    public String indexBuildTail(Index index) {
        String value = buildOption(index, "ONLINE", "ORACLE_ONLINE");
        return isOn(value) ? " ONLINE" : "";
    }

    @Override
    public String indexBuildReviewComment(Index index) {
        String value = buildOption(index, "ONLINE", "ORACLE_ONLINE");
        if (value.isBlank() || isOff(value)) return "";
        if (isOn(value)) {
            return "PROMPT [INDEX BUILD REVIEW][ORACLE] ONLINE is explicit; DML remains available during the build, but parallel DML and documented ONLINE restrictions must be reviewed.";
        }
        return "PROMPT [INDEX BUILD ISSUE][ORACLE] ONLINE=" + value
                + " is invalid; expected ON/OFF. The build directive was not emitted.";
    }

    private String buildOption(Index index, String... keys) {
        if (index == null || index.buildOptions().isEmpty()) return "";
        for (String key : keys) {
            for (var entry : index.buildOptions().entrySet()) {
                if (entry.getKey().equalsIgnoreCase(key) && entry.getValue() != null) {
                    String value = entry.getValue().trim().toUpperCase(Locale.ROOT);
                    if (!value.isBlank()) return value;
                }
            }
        }
        return "";
    }

    private boolean isOn(String value) {
        return Set.of("ON", "TRUE", "YES", "1").contains(value);
    }

    private boolean isOff(String value) {
        return Set.of("OFF", "FALSE", "NO", "0").contains(value);
    }

    @Override
    public String integratedDeploymentGuard() {
        String nl = System.lineSeparator();
        return "WHENEVER OSERROR EXIT FAILURE ROLLBACK" + nl
                + "WHENEVER SQLERROR EXIT SQL.SQLCODE ROLLBACK";
    }

    @Override
    public String scriptPreamble(String source, String schemaName) {
        String nl = System.lineSeparator();
        return "PROMPT ==============================================================" + nl
                + "PROMPT SchemaForge Offline Oracle DDL" + nl
                + (source == null ? "" : "PROMPT Source File : " + source + nl)
                + "PROMPT Schema      : " + schemaName + nl
                + "PROMPT ==============================================================" + nl
                + "WHENEVER SQLERROR EXIT SQL.SQLCODE ROLLBACK;";
    }

    @Override
    public String commentClientPreamble() {
        String nl = System.lineSeparator();
        return "SET DEFINE OFF" + nl + "SET SQLBLANKLINES ON";
    }

    @Override
    public String warningLine(String text) {
        return "PROMPT " + text;
    }

    @Override
    public String infrastructureProvisioningTemplate(Identifier schemaName) {
        Objects.requireNonNull(schemaName, "schemaName must not be null");
        String schema = quote(schemaName);
        String nl = System.lineSeparator();
        return "PROMPT [INFRASTRUCTURE TEMPLATE][ORACLE] DBA review required; values are placeholders." + nl
                + "-- Optional permanent tablespace for application data:" + nl
                + "-- CREATE TABLESPACE TS_" + schema + nl
                + "--   DATAFILE '<DATAFILE_PATH>/ts_" + schema.toLowerCase(Locale.ROOT) + "_01.dbf'" + nl
                + "--   SIZE <INITIAL_SIZE> AUTOEXTEND ON NEXT <NEXT_SIZE> MAXSIZE <MAX_SIZE>" + nl
                + "--   EXTENT MANAGEMENT LOCAL SEGMENT SPACE MANAGEMENT AUTO;" + nl
                + "-- Optional dedicated index tablespace:" + nl
                + "-- CREATE TABLESPACE ITS_" + schema + nl
                + "--   DATAFILE '<DATAFILE_PATH>/its_" + schema.toLowerCase(Locale.ROOT) + "_01.dbf'" + nl
                + "--   SIZE <INITIAL_SIZE> AUTOEXTEND ON NEXT <NEXT_SIZE> MAXSIZE <MAX_SIZE>" + nl
                + "--   EXTENT MANAGEMENT LOCAL SEGMENT SPACE MANAGEMENT AUTO;";
    }

    @Override
    public String schemaBootstrapStatement(Identifier schemaName) {
        Objects.requireNonNull(schemaName, "schemaName must not be null");
        String schema = quote(schemaName);
        String nl = System.lineSeparator();
        return "PROMPT [SCHEMA BOOTSTRAP] Oracle schema " + schema
                + " is created by CREATE USER and must be provisioned by a DBA." + nl
                + "-- Secure provisioning template; intentionally not executed by SchemaForge:" + nl
                + "-- CREATE USER " + schema + " IDENTIFIED BY \"<SECURE_PASSWORD>\"" + nl
                + "--   DEFAULT TABLESPACE TS_" + schema + " TEMPORARY TABLESPACE TEMP" + nl
                + "--   QUOTA UNLIMITED ON TS_" + schema + nl
                + "--   QUOTA UNLIMITED ON ITS_" + schema + ";" + nl
                + "-- GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE VIEW," + nl
                + "--       CREATE PROCEDURE, CREATE TRIGGER TO " + schema + ";";
    }
}
