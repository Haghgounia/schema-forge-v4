package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.domain.model.CheckConstraint;
import com.behsazan.schemaforge.domain.model.Column;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.valueobject.DataType;
import com.behsazan.schemaforge.domain.valueobject.DefaultValue;
import com.behsazan.schemaforge.domain.valueobject.Description;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import com.behsazan.schemaforge.specification.validation.DefaultCheckCompatibilityValidator;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Seven-DBMS offline negative acceptance. A live DBMS gate is still required for GA. */
class InputSqlSafetyValidator7DbmsTest {
    private final InputSqlSafetyValidator validator = new InputSqlSafetyValidator();

    @Test
    void unknownCheckColumnBlocksAllSevenDatabaseTargets() {
        Table table = Table.builder("APP", "RECORDS")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 10, 0)))
                .addCheck(new CheckConstraint(Identifier.of("CK_BAD"), "MISSING_FIELD > 0"))
                .build();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            List<ValidationIssue> issues = validator.validateTable(
                    platform, DialectFactory.create(platform), table);
            assertTrue(issues.stream().anyMatch(issue -> "CHECK_UNKNOWN_COLUMN".equals(issue.code())
                            && "ERROR".equals(issue.severity())), platform.name());
        }
        assertEquals(7, DatabasePlatform.values().length);
    }

    @Test
    void maliciousGrantOptionCannotBePassedToAnyDialect() {
        Table table = Table.builder("APP", "RECORDS")
                .addColumn(Column.required("ID", DataType.numeric("NUMBER", 10, 0)))
                .physicalOption("GRANTS", "SELECT TO APP_READ; DROP TABLE APP.RECORDS")
                .build();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            List<ValidationIssue> issues = validator.validateTable(
                    platform, DialectFactory.create(platform), table);
            assertFalse(issues.isEmpty(), platform.name());
            assertTrue(issues.stream().allMatch(issue -> "ERROR".equals(issue.severity())), platform.name());
        }
    }

    @Test
    void literalStatementTerminatorWithinStringDoesNotTriggerInjectionFinding() {
        Table table = Table.builder("APP", "RECORDS")
                .addColumn(Column.required("STATUS", DataType.varchar("VARCHAR2", 32)))
                .addCheck(new CheckConstraint(Identifier.of("CK_SAFE"), "STATUS IN ('A;B', 'C')"))
                .build();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            List<ValidationIssue> issues = validator.validateTable(
                    platform, DialectFactory.create(platform), table);
            assertTrue(issues.isEmpty(), platform.name() + ": " + issues);
        }
    }

    @Test
    void unsafeDefaultCheckAndIndexExpressionsAreDetectedForAllSevenDbms() {
        Column amount = new Column(Identifier.of("AMOUNT"), DataType.numeric("NUMBER", 10, 0),
                false, new DefaultValue("0; DELETE FROM APP.RECORDS"), Description.empty(), false, 1);
        Table table = Table.builder("APP", "RECORDS")
                .addColumn(amount)
                .addCheck(new CheckConstraint(Identifier.of("CK_BAD_SQL"),
                        "AMOUNT > 0; DROP TABLE APP.RECORDS"))
                .addIndex(new com.behsazan.schemaforge.domain.model.Index(
                        Identifier.of("IX_UNSAFE"),
                        List.of(com.behsazan.schemaforge.domain.model.IndexColumn.expression(
                                "AMOUNT; DELETE FROM APP.RECORDS")),
                        com.behsazan.schemaforge.domain.enums.IndexType.NORMAL, Description.empty()))
                .build();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            var issues = validator.validateTable(platform, DialectFactory.create(platform), table);
            assertTrue(issues.stream().anyMatch(i -> "DEFAULT_SQL_FRAGMENT_UNSAFE".equals(i.code())), platform.name());
            assertTrue(issues.stream().anyMatch(i -> "CHECK_SQL_FRAGMENT_UNSAFE".equals(i.code())), platform.name());
            assertTrue(issues.stream().anyMatch(i -> "INDEX_SQL_FRAGMENT_UNSAFE".equals(i.code())), platform.name());
        }
    }

    @Test
    void exactDefaultCheckContradictionIsAnErrorNotAWarning() {
        Column status = new Column(Identifier.of("STATUS"), DataType.varchar("VARCHAR2", 32),
                false, new DefaultValue("'PENDING'"), Description.empty(), false, 1);
        Table table = Table.builder("APP", "RECORDS")
                .addColumn(status)
                .addCheck(new CheckConstraint(Identifier.of("CK_STATUS"),
                        "STATUS IN ('ACTIVE', 'INACTIVE')"))
                .build();
        var issues = new DefaultCheckCompatibilityValidator()
                .validate(DatabaseSchema.builder("APP").addTable(table).build());
        assertEquals(1, issues.size());
        assertEquals("ERROR", issues.getFirst().severity());
        assertEquals("DEFAULT_CHECK_INCOMPATIBLE", issues.getFirst().code());
    }
}
