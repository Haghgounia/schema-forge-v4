package com.behsazan.schemaforge.generation.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GrantSqlPolicyTest {
    @Test
    void acceptsOnlyConservativePrivilegeAndPrincipalGrammar() {
        var grants = GrantSqlPolicy.parse("SELECT, INSERT TO APP_WRITER; UPDATE TO APP_WRITER");
        assertEquals(2, grants.size());
        assertEquals("SELECT, INSERT", grants.getFirst().privileges());
        assertEquals("APP_WRITER", grants.getFirst().principal());
    }

    @Test
    void rejectsUnknownPrivilegeSqlAndQuotedPrincipal() {
        assertThrows(IllegalArgumentException.class,
                () -> GrantSqlPolicy.parse("SELECT TO APP_WRITER; DROP TABLE APP.RECORDS"));
        assertThrows(IllegalArgumentException.class,
                () -> GrantSqlPolicy.parse("SELECT TO APP_WRITER -- comment"));
        assertThrows(IllegalArgumentException.class,
                () -> GrantSqlPolicy.parse("SELECT TO \"APP_WRITER\""));
        assertThrows(IllegalArgumentException.class,
                () -> GrantSqlPolicy.parse("ALL PRIVILEGES TO APP_WRITER"));
    }
}
