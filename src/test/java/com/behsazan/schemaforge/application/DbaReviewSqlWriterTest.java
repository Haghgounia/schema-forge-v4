package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactOrigin;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DbaReviewSqlWriterTest {
    @TempDir Path root;

    @Test
    void issuesProduceOnlyCommentLinesNeverExecutableSql() throws Exception {
        var context = ArtifactGenerationContext.create(ArtifactOrigin.ENTERPRISE_ARCHITECT, "bad.xml");
        var file = new DbaReviewSqlWriter().write(root, context, DatabasePlatform.ORACLE,
                "APP.RECORDS", List.of(new ValidationIssue("ERROR", "CHECK_UNKNOWN_COLUMN",
                        "tables.RECORDS.checks.CK_BAD", "Unknown field\nDROP TABLE USERS;")));
        String content = Files.readString(file);
        assertTrue(content.lines().allMatch(line -> line.startsWith("--")));
        assertTrue(content.contains("CHECK_UNKNOWN_COLUMN"));
        assertTrue(file.toString().contains("reports"));
        assertEquals(1, context.ledger().snapshot().stream()
                .filter(item -> item.type() == ArtifactType.ISSUE_REPORT).count());
    }
}
