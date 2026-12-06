package com.behsazan.schemaforge.generation;

import com.behsazan.schemaforge.dialect.oracle.OracleDialect;
import com.behsazan.schemaforge.dialect.postgresql.PostgreSqlDialect;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.PrimaryKey;
import com.behsazan.schemaforge.domain.model.Sequence;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.DefaultValue;
import com.behsazan.schemaforge.domain.valueobject.Description;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.domain.valueobject.QualifiedName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OracleSequenceBoundRegressionTest {
    private static DatabaseSchema schema(DataType type) {
        Column id = new Column(Identifier.of("ID"), type, false,
                new DefaultValue(null), Description.empty(), true, 1);
        Table table = Table.builder("IAM", "ENTRIES")
                .addColumn(id)
                .primaryKey(new PrimaryKey(Identifier.of("PK_ENTRIES"), List.of(Identifier.of("ID"))))
                .build();
        return DatabaseSchema.builder("IAM").addTable(table).build();
    }

    @Test
    void oracleNumber3BoundIs999AndIntegratedRenderingAgrees() {
        DatabaseSchema schema = schema(DataType.numeric("NUMBER", 3, 0));
        DdlGenerator generator = new DdlGenerator(new OracleDialect());
        String expected = "CREATE SEQUENCE IAM.SEQ_ENTRIES START WITH 1 INCREMENT BY 1 MAXVALUE 999 NOCACHE NOCYCLE NOORDER;";
        assertTrue(generator.generate(schema).contains(expected));
        assertTrue(generator.renderIntegratedPreTableStatements(schema).contains(expected));
    }

    @Test
    void oracleNumber19UsesBigIntegerRatherThanLong() {
        String sql = new DdlGenerator(new OracleDialect()).generate(schema(DataType.numeric("NUMBER", 19, 0)));
        assertTrue(sql.contains("MAXVALUE 9999999999999999999 NOCACHE NOCYCLE NOORDER;"));
    }

    @Test
    void oraclePrecision38CapsAtThe28DigitSequenceLimit() {
        String sql = new DdlGenerator(new OracleDialect()).generate(schema(DataType.numeric("NUMBER", 38, 0)));
        assertTrue(sql.contains("MAXVALUE " + "9".repeat(28) + " NOCACHE NOCYCLE NOORDER;"));
    }

    @Test
    void unknownPrecisionOrFractionalScaleDoesNotGuessMaximum() {
        DdlGenerator generator = new DdlGenerator(new OracleDialect());
        String unknown = generator.generate(schema(DataType.simple("NUMBER")));
        String fractional = generator.generate(schema(DataType.numeric("NUMBER", 5, 2)));
        assertTrue(unknown.contains("CREATE SEQUENCE IAM.SEQ_ENTRIES START WITH 1 INCREMENT BY 1 NOCACHE"));
        assertTrue(fractional.contains("CREATE SEQUENCE IAM.SEQ_ENTRIES START WITH 1 INCREMENT BY 1 NOCACHE"));
        assertFalse(unknown.contains("MAXVALUE "));
        assertFalse(fractional.contains("MAXVALUE "));
    }

    @Test
    void explicitSequenceMaximumRemainsAuthoritative() {
        DatabaseSchema schema = DatabaseSchema.builder("IAM")
                .addTable(schema(DataType.numeric("NUMBER", 3, 0)).tables().getFirst())
                .addSequence(new Sequence(QualifiedName.of("IAM", "SEQ_ENTRIES"),
                        1, 1, 1L, 800L, false, null, Description.empty()))
                .build();
        String sql = new DdlGenerator(new OracleDialect()).generate(schema);
        assertTrue(sql.contains("MAXVALUE 800 MINVALUE 1"));
        assertFalse(sql.contains("MAXVALUE 999"));
    }

    @Test
    void otherDialectsDoNotUseOracleBoundPolicy() {
        String sql = new DdlGenerator(new PostgreSqlDialect()).generate(schema(DataType.numeric("NUMERIC", 3, 0)));
        assertFalse(sql.contains("MAXVALUE 999"));
    }
}
