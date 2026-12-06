package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactPaths;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Comment-only, non-executable evidence file; never placed under ddl/ or migration/. */
public final class DbaReviewSqlWriter {
    public Path write(Path root, ArtifactGenerationContext context, DatabasePlatform platform,
                      String logicalName, List<ValidationIssue> findings) throws IOException {
        String safeName = logicalName == null ? "input" : logicalName.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (safeName.length() > 90) safeName = safeName.substring(0, 90);
        Path relative = Path.of("reports", "input-safety", platform.commandLineName(),
                safeName + "_" + context.generationTimestamp() + ".review.sql");
        Path target = root.resolve(relative);
        Files.createDirectories(target.getParent());
        StringBuilder sql = new StringBuilder()
                .append("-- SCHEMAFORGE DBA REVIEW ONLY - NOT EXECUTABLE\n")
                .append("-- ExecutionDisposition: BLOCKED\n")
                .append("-- DBMS: ").append(platform.commandLineName()).append('\n')
                .append("-- No automatic repair was applied; consult original input and canonical JSON for complete evidence.\n");
        for (ValidationIssue issue : findings) {
            sql.append("-- ------------------------------------------------------------\n")
                    .append("-- Severity: ").append(safe(issue.severity())).append('\n')
                    .append("-- Code: ").append(safe(issue.code())).append('\n')
                    .append("-- Source object: ").append(safe(issue.path())).append('\n')
                    .append("-- Finding: ").append(safe(issue.message())).append('\n')
                    .append("-- DBA action: Review source specification and approve a corrected model.\n");
        }
        Files.writeString(target, sql.toString(), StandardCharsets.UTF_8);
        context.ledger().generated(context, ArtifactType.ISSUE_REPORT, platform,
                logicalName, ArtifactPaths.relative(root, target), "application/sql", "DbaReviewSqlWriter");
        return target;
    }

    private static String safe(String input) {
        if (input == null) return "";
        String flattened = input.replace('\r', ' ').replace('\n', ' ')
                .replace((char) 0x2028, ' ').replace((char) 0x2029, ' ')
                .replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (flattened.matches("(?i).*\\b(?:password|secret|private.key|credential)\\b.*")) {
            return "[REDACTED: sensitive diagnostic]";
        }
        return flattened.length() <= 500 ? flattened : flattened.substring(0, 500) + " [TRUNCATED]";
    }
}
