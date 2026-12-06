package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.domain.model.CheckConstraint;
import com.behsazan.schemaforge.domain.valueobject.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Portability gate must reject unreviewed Oracle CHECKs, not silently rewrite them. */
class EaDialectExpressionGuardRegressionTest {
    @Test
    void threeArgumentOracleRegexpRemainsOracleOnlyUntilVerified() {
        var check = new CheckConstraint(Identifier.of("CK_PRINCIPALS_UUID"),
                "REGEXP_LIKE(PRINCIPAL_UUID, '^[0-9a-f]{8}$', 'c')");
        assertNull(EaDialectExpressionGuard.checkBlockReason(DatabasePlatform.ORACLE, check));
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            if (platform == DatabasePlatform.ORACLE) continue;
            assertNotNull(EaDialectExpressionGuard.checkBlockReason(platform, check), platform.name());
        }
    }

    @Test
    void knownTwoArgAsciiPatternRemainsPortableToReviewedAdapters() {
        var check = new CheckConstraint(Identifier.of("CK_CURRENCY"),
                "REGEXP_LIKE(CURRENCY_CODE, '^[A-Z]{3}$')");
        assertNull(EaDialectExpressionGuard.checkBlockReason(DatabasePlatform.ORACLE, check));
        assertNull(EaDialectExpressionGuard.checkBlockReason(DatabasePlatform.POSTGRESQL, check));
        assertNull(EaDialectExpressionGuard.checkBlockReason(DatabasePlatform.SQLSERVER, check));
    }

    @Test
    void uncheckedPatternsAreNotClaimedPortable() {
        var check = new CheckConstraint(Identifier.of("CK_CODE"),
                "REGEXP_LIKE(CODE, '.*')");
        assertNotNull(EaDialectExpressionGuard.checkBlockReason(DatabasePlatform.POSTGRESQL, check));
        assertNotNull(EaDialectExpressionGuard.checkBlockReason(DatabasePlatform.SQLSERVER, check));
    }
}
