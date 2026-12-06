package com.behsazan.schemaforge.dialect.oracle;

import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.PrimaryKey;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.model.UniqueKey;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.generation.DdlGenerator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OracleTemporalKeyGuardRegressionTest {
    private static Table table(String typeName, boolean withKey) {
        Table.Builder builder = Table.builder("IAM", "ROLE_PERMISSIONS")
                .addColumn(Column.required("ID", DataType.simple("NUMBER")))
                .addColumn(Column.required("ACCESS_ROLE_ID", DataType.simple("NUMBER")))
                .addColumn(Column.required("VALID_FROM", DataType.simple(typeName)))
                .primaryKey(new PrimaryKey(Identifier.of("PK_ROLE_PERMISSIONS"),
                        List.of(Identifier.of("ID"))));
        if (withKey) {
            builder.addUniqueKey(new UniqueKey(Identifier.of("UK_ROLE_PERMISSIONS"),
                    List.of(Identifier.of("ACCESS_ROLE_ID"), Identifier.of("VALID_FROM"))));
        }
        return builder.build();
    }

    @Test
    void blocksTstzUniqueKeyBeforeSqlRendering() {
        Table table = table("TIMESTAMP_WITH_TIME_ZONE", true);
        String reason = OracleTemporalKeyGuard.tableBlockReason(table);
        assertNotNull(reason);
        assertTrue(reason.contains("ORACLE-KEY-TSTZ-001"));
        assertTrue(reason.contains("VALID_FROM"));
        assertThrows(IllegalArgumentException.class,
                () -> new OracleDialect().validateTable(table));
        assertThrows(IllegalArgumentException.class,
                () -> new DdlGenerator(new OracleDialect()).renderMigrationAddUniqueKey(
                        table, table.uniqueKeys().getFirst()));
    }

    @Test
    void blocksOraclePhysicalTypeWithPrecision() {
        Table table = Table.builder("IAM", "ROLE_ASSIGNMENTS")
                .addColumn(Column.required("ID", DataType.simple("NUMBER")))
                .addColumn(Column.required("VALID_FROM", new DataType(
                        Identifier.of("TIMESTAMP_WITH_TIME_ZONE"), null, 6, null)))
                .primaryKey(new PrimaryKey(Identifier.of("PK_ROLE_ASSIGNMENTS"),
                        List.of(Identifier.of("VALID_FROM"))))
                .build();
        assertTrue(OracleTemporalKeyGuard.tableBlockReason(table).contains("PRIMARY KEY"));
    }

    @Test
    void doesNotBlockTimestampWithoutTimeZoneOrLocalTimeZone() {
        assertNull(OracleTemporalKeyGuard.tableBlockReason(table("TIMESTAMP", true)));
        assertNull(OracleTemporalKeyGuard.tableBlockReason(table("TIMESTAMP_WITH_LOCAL_TIME_ZONE", true)));
    }

    @Test
    void doesNotBlockUnindexedTstzColumn() {
        assertNull(OracleTemporalKeyGuard.tableBlockReason(table("TIMESTAMP_WITH_TIME_ZONE", false)));
    }
}
