package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactPaths;
import com.behsazan.schemaforge.artifact.ArtifactType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Non-executable model-only Oracle compatibility report; written before DDL rendering. */
public final class OracleDialectPreflightReportWriter {
    private static final String PRODUCER = "OracleDialectPreflightReportWriter";

    public Path write(Path root, ArtifactGenerationContext context,
                      OracleDialectPreflight.Result result) throws IOException {
        Objects.requireNonNull(root);
        Objects.requireNonNull(context);
        Objects.requireNonNull(result);
        Path path = root.resolve("reports/dialect-validation/oracle.txt");
        StringBuilder report = new StringBuilder();
        report.append("SchemaForge Oracle Dialect Compatibility - Pre-generation\n")
                .append("======================================================\n")
                .append("CONTRACT: ").append(OracleDialectPreflight.CONTRACT).append('\n')
                .append("STATUS: ").append(result.status()).append('\n')
                .append("SCOPE: REQUESTED_MODEL_TABLES\n")
                .append("COVERAGE: ").append(OracleDialectPreflight.COVERAGE).append('\n')
                .append("ALL_ORACLE_RULES_EVALUATED: false\n")
                .append("EVALUATED_TABLES: ").append(result.evaluatedTables()).append('\n')
                .append("ERROR_COUNT: ").append(result.errorCount()).append('\n')
                .append("BLOCKED_TABLES: ").append(result.blockedTableCount()).append("\n\n");
        for (OracleDialectPreflight.Issue issue : result.issues()) {
            report.append("ISSUE: ").append(clean(issue.code())).append('\n')
                    .append("  SEVERITY: ").append(clean(issue.severity())).append('\n')
                    .append("  TABLE: ").append(clean(issue.table())).append('\n')
                    .append("  CONSTRAINT: ").append(clean(issue.constraint())).append('\n')
                    .append("  COLUMN: ").append(clean(issue.column())).append('\n')
                    .append("  REASON: ").append(clean(issue.reason())).append("\n\n");
        }
        report.append("NOTE: This model-only preflight covers the named Oracle restriction;\n")
                .append("it is not a full-schema audit or a certification of all Oracle SQL.\n")
                .append("Canonical model validation and Schema Parity are reported separately.\n")
                .append("No DDL or DML is included.\n");
        Files.createDirectories(path.getParent());
        Files.writeString(path, report.toString(), StandardCharsets.UTF_8);
        context.ledger().generated(context, ArtifactType.ISSUE_REPORT, null,
                "dialect-validation.oracle", ArtifactPaths.relative(root, path),
                "text/plain", PRODUCER);
        return path;
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\r', ' ').replace('\n', ' ')
                .replace('\u2028', ' ').replace('\u2029', ' ').replace('\0', ' ').trim();
    }
}
