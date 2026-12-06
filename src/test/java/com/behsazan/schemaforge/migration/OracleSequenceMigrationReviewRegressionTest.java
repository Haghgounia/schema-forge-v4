package com.behsazan.schemaforge.migration;

import com.behsazan.schemaforge.application.DatabasePlatform;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.PrimaryKey;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.DefaultValue;
import com.behsazan.schemaforge.domain.valueobject.Description;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OracleSequenceMigrationReviewRegressionTest {
    private static Table table(DataType type, boolean identity, String defaultExpression, boolean pk) {
        Column id = new Column(Identifier.of("REVIEW_ITEM_ID"), type, false,
                new DefaultValue(defaultExpression), Description.empty(), identity, 1);
        Table.Builder builder = Table.builder("IAM", "ACCESS_REVIEW_ITEMS").addColumn(id);
        if (pk) builder.primaryKey(new PrimaryKey(Identifier.of("PK_ACCESS_REVIEW_ITEMS"),
                List.of(Identifier.of("REVIEW_ITEM_ID"))));
        return builder.build();
    }
    private static String render(DataType type, boolean liveIdentity, String liveDefault,
                                 boolean desiredIdentity, boolean pk, boolean confirmDestructive) {
        Table before = table(type, liveIdentity, liveDefault, pk);
        Table after = table(type, desiredIdentity, null, pk);
        return new MigrationSqlRenderer().render(
                new SchemaDiffEngine().diff(DatabasePlatform.ORACLE, before, after),
                new MigrationRenderOptions(confirmDestructive));
    }

    @Test
    void proposesOnlyCommentedStatementsForMissingDefaultOnNumber19Pk() {
        String sql = render(DataType.numeric("NUMBER", 19, 0), false, null, true, true, false);
        assertTrue(sql.contains("[REVIEW][ORACLE-SEQ-DEFAULT-001]"));
        assertTrue(sql.contains("-- SELECT MAX(REVIEW_ITEM_ID) AS MAX_PK FROM IAM.ACCESS_REVIEW_ITEMS;"));
        assertTrue(sql.contains("-- SELECT SEQUENCE_OWNER, SEQUENCE_NAME"));
        assertTrue(sql.contains("-- CREATE SEQUENCE IAM.SEQ_ACCESS_REVIEW_ITEMS START WITH 1 INCREMENT BY 1 MINVALUE 1 "
                + "MAXVALUE 9999999999999999999 NOCACHE NOCYCLE NOORDER;"));
        assertTrue(sql.contains("-- ALTER SEQUENCE IAM.SEQ_ACCESS_REVIEW_ITEMS MAXVALUE 9999999999999999999 NOCYCLE;"));
        assertTrue(sql.contains("-- ALTER TABLE IAM.ACCESS_REVIEW_ITEMS MODIFY "
                + "(REVIEW_ITEM_ID DEFAULT IAM.SEQ_ACCESS_REVIEW_ITEMS.NEXTVAL);"));
        assertFalse(sql.lines().anyMatch(line -> line.startsWith("CREATE SEQUENCE ")
                || line.startsWith("ALTER SEQUENCE ") || line.startsWith("ALTER TABLE ")));
    }

    @Test
    void number3SuggestsMaxValue999EvenWhenConfirmed() {
        String sql = render(DataType.numeric("NUMBER", 3, 0), false, null, true, true, true);
        assertTrue(sql.contains("-- CREATE SEQUENCE IAM.SEQ_ACCESS_REVIEW_ITEMS START WITH 1 "
                + "INCREMENT BY 1 MINVALUE 1 MAXVALUE 999 NOCACHE NOCYCLE NOORDER;"));
        assertFalse(sql.lines().anyMatch(line -> line.startsWith("ALTER TABLE ")),
                "confirmDestructive never automatically activates the manual review proposal");
    }

    @Test
    void oracleCatalogLiteralNullDefaultIsNotARealDefault() {
        // JDBC Oracle ALL_TAB_COLS can return DATA_DEFAULT as the expression text "NULL".
        // SchemaDiffEngine already treats it as no default, but the old review guard
        // accidentally treated DefaultValue("NULL") as a material default.
        String sql = render(DataType.numeric("NUMBER", 19, 0), false,
                "NULL", true, true, false);
        assertTrue(sql.contains("ALTER_IDENTITY REVIEW_ITEM_ID"));
        assertTrue(sql.contains("[REVIEW][ORACLE-SEQ-DEFAULT-001]"));
        assertTrue(sql.contains("-- ALTER TABLE IAM.ACCESS_REVIEW_ITEMS MODIFY "
                + "(REVIEW_ITEM_ID DEFAULT IAM.SEQ_ACCESS_REVIEW_ITEMS.NEXTVAL);"));
        assertFalse(sql.lines().anyMatch(line -> line.startsWith("ALTER TABLE ")
                || line.startsWith("CREATE SEQUENCE ") || line.startsWith("ALTER SEQUENCE ")));
    }

    @Test
    void oracleCatalogParenthesizedNullIsAlsoEffectivelyAbsent() {
        String sql = render(DataType.numeric("NUMBER", 19, 0), false,
                " ( NULL ) ", true, true, false);
        assertTrue(sql.contains("[REVIEW][ORACLE-SEQ-DEFAULT-001]"));
    }

    @Test
    void materialExistingDefaultMustNotBeOverwrittenBySuggestion() {
        String sql = render(DataType.numeric("NUMBER", 19, 0), false,
                "42", true, true, false);
        assertTrue(sql.contains("ALTER_IDENTITY REVIEW_ITEM_ID"));
        assertFalse(sql.contains("[REVIEW][ORACLE-SEQ-DEFAULT-001]"));
    }

    @Test
    void migrationServicePathIncludesSuggestionForLiveOracleNullDefault() {
        Table before = table(DataType.numeric("NUMBER", 19, 0), false, "NULL", true);
        Table desired = table(DataType.numeric("NUMBER", 19, 0), true, null, true);
        String sql = new MigrationGenerationService().generate(
                DatabasePlatform.ORACLE, before, desired,
                MigrationRenderOptions.safeDefaults()).sql();
        assertTrue(sql.contains("[REVIEW][ORACLE-SEQ-DEFAULT-001]"));
        assertTrue(sql.contains("-- ALTER TABLE IAM.ACCESS_REVIEW_ITEMS MODIFY "
                + "(REVIEW_ITEM_ID DEFAULT IAM.SEQ_ACCESS_REVIEW_ITEMS.NEXTVAL);"));
    }

    @Test
    void existingSequenceDefaultNeverGetsReplacementCreateProposal() {
        String sql = render(DataType.numeric("NUMBER", 19, 0), false,
                "IAM.SEQ_ACCESS_REVIEW_ITEMS.NEXTVAL", true, true, false);
        assertFalse(sql.contains("ORACLE-SEQ-DEFAULT-001"));
        assertFalse(sql.contains("ALTER_DEFAULT REVIEW_ITEM_ID"));
    }

    @Test
    void doesNotSuggestSequenceForNonPrimaryKeyIdentityFlag() {
        String sql = render(DataType.numeric("NUMBER", 10, 0), false, null, true, false, false);
        assertTrue(sql.contains("ALTER_IDENTITY REVIEW_ITEM_ID"));
        assertFalse(sql.contains("ORACLE-SEQ-DEFAULT-001"));
    }

    @Test
    void missingPrecisionWarnsInsteadOfInventingCapacity() {
        String sql = render(DataType.simple("NUMBER"), false, null, true, true, false);
        assertTrue(sql.contains("MAXVALUE cannot be inferred safely"));
        assertTrue(sql.contains("-- CREATE SEQUENCE IAM.SEQ_ACCESS_REVIEW_ITEMS"));
        assertFalse(sql.contains("-- ALTER SEQUENCE IAM.SEQ_ACCESS_REVIEW_ITEMS MAXVALUE"));
    }
}
