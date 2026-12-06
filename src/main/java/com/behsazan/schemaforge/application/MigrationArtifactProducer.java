package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactNamingPolicy;
import com.behsazan.schemaforge.artifact.ArtifactPaths;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.dialect.NumericMappingStrategy;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.metadata.repository.MetadataRepository;
import com.behsazan.schemaforge.migration.MigrationArtifact;
import com.behsazan.schemaforge.migration.MigrationFileWriter;
import com.behsazan.schemaforge.migration.MigrationGenerationService;
import com.behsazan.schemaforge.migration.MigrationRenderOptions;
import com.behsazan.schemaforge.migration.TableMigrationPlan;
import com.behsazan.schemaforge.migration.TableObjectChangeKind;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Produces Flyway-compatible migration artifacts from a prepared desired schema and live metadata.
 *
 * <p>This class owns migration artifact orchestration only. It does not change diff rules, SQL
 * rendering, Flyway naming, metadata lookup semantics, or migration safety options.</p>
 */
public final class MigrationArtifactProducer {
    private static final Logger LOGGER = LoggerFactory.getLogger(MigrationArtifactProducer.class);

    private final ArtifactNamingPolicy artifactNamingPolicy;
    private final MigrationGenerationService migrationGenerationService;
    private final MigrationFileWriter migrationFileWriter;

    public MigrationArtifactProducer(ArtifactNamingPolicy artifactNamingPolicy) {
        this(artifactNamingPolicy, new MigrationGenerationService(), new MigrationFileWriter());
    }

    public MigrationArtifactProducer(
            ArtifactNamingPolicy artifactNamingPolicy,
            NumericMappingStrategy numericMappingStrategy) {
        this(artifactNamingPolicy, new MigrationGenerationService(numericMappingStrategy), new MigrationFileWriter());
    }

    public MigrationArtifactProducer(
            ArtifactNamingPolicy artifactNamingPolicy,
            MigrationGenerationService migrationGenerationService,
            MigrationFileWriter migrationFileWriter) {
        this.artifactNamingPolicy = Objects.requireNonNull(
                artifactNamingPolicy, "artifactNamingPolicy must not be null");
        this.migrationGenerationService = Objects.requireNonNull(
                migrationGenerationService, "migrationGenerationService must not be null");
        this.migrationFileWriter = Objects.requireNonNull(
                migrationFileWriter, "migrationFileWriter must not be null");
    }

    /**
     * Writes additional Flyway-compatible ALTER scripts for desired tables that already exist.
     *
     * <p>This remains deliberately additive: normal CREATE DDL is generated independently before
     * this method is called. A missing live table, an unavailable metadata repository, or an empty
     * diff never suppresses the normal CREATE artifact.</p>
     */
    public void writeMigrationArtifacts(
            DatabaseSchema schema,
            MetadataRepository repository,
            Path output,
            DatabasePlatform platform,
            ArtifactGenerationContext context) throws IOException {
        writeMigrationArtifacts(schema, repository, output, platform, context, null);
    }

    /**
     * Writes migration artifacts while honoring canonical fail-closed table validation.
     * Existing callers may use the five-argument overload; EA generation supplies its canonical
     * validation report so invalid desired tables cannot leak into executable ALTER scripts.
     */
    public void writeMigrationArtifacts(
            DatabaseSchema schema,
            MetadataRepository repository,
            Path output,
            DatabasePlatform platform,
            ArtifactGenerationContext context,
            ValidationReport validationReport) throws IOException {
        writeMigrationArtifacts(schema, repository, output, platform, context, validationReport, null);
    }

    /**
     * Records the independent comparison outcome even when the dialect refuses executable SQL.
     * The optional assessment is request-local; existing callers retain their old artifact contract.
     */
    public void writeMigrationArtifacts(
            DatabaseSchema schema,
            MetadataRepository repository,
            Path output,
            DatabasePlatform platform,
            ArtifactGenerationContext context,
            ValidationReport validationReport,
            SchemaParityAssessment assessment) throws IOException {
        writeMigrationArtifacts(schema, repository, output, platform, context,
                validationReport, assessment, null);
    }

    /**
     * Oracle-first unified companion artifacts. Only this overload opts in to the
     * new control pack so existing non-EA callers preserve their output contract.
     */
    public void writeMigrationArtifacts(
            DatabaseSchema schema,
            MetadataRepository repository,
            Path output,
            DatabasePlatform platform,
            ArtifactGenerationContext context,
            ValidationReport validationReport,
            SchemaParityAssessment assessment,
            MigrationControlAssessment migrationControls) throws IOException {
        if (migrationControls != null && migrationControls.platform() != platform) {
            throw new IllegalArgumentException("migration controls platform must match");
        }
        MigrationControlArtifactWriter controlWriter = migrationControls == null
                ? null : new MigrationControlArtifactWriter();
        Objects.requireNonNull(schema, "schema must not be null");
        Objects.requireNonNull(repository, "repository must not be null");
        Objects.requireNonNull(output, "output must not be null");
        Objects.requireNonNull(platform, "platform must not be null");
        Objects.requireNonNull(context, "context must not be null");

        // An independent call to this producer must honor the same model safety
        // preflight as EA and Word. Null validationReport is not permission to emit
        // unsafe source CHECK, DEFAULT, GRANTS or generated expressions.
        var safetyDialect = DialectFactory.create(platform);
        List<ValidationIssue> inputSafetyIssues = new InputSqlSafetyValidator()
                .validate(platform, safetyDialect, schema);
        validationReport = InputSqlSafetyValidator.merge(validationReport, inputSafetyIssues);

        if (!repository.available()) {
            for (Table table : schema.tables()) {
                Optional<ValidationIssue> canonicalError = canonicalTableError(validationReport, table);
                String logicalName = tableSchema(schema, table) + "." + table.qualifiedName().name().value();
                String renderBlock = migrationRenderSafetyBlockReason(validationReport, table,
                        EaDialectExpressionGuard.tableBlockReason(platform, table));
                if (canonicalError.isPresent()) {
                    blockCanonicalMigration(schema, table, platform, context, canonicalError.get());
                    if (assessment != null) assessment.recordNotEvaluated(logicalName, "BLOCKED",
                            "CANONICAL_VALIDATION_ERROR: " + canonicalError.get().code());
                } else if (renderBlock != null) {
                    String reason = "MIGRATION_BLOCKED: " + renderBlock + "; METADATA_UNAVAILABLE";
                    context.ledger().blocked(context, ArtifactType.MIGRATION, platform,
                            logicalName, "MigrationGenerationService", reason);
                    if (assessment != null) assessment.recordNotEvaluated(logicalName, "BLOCKED", reason);
                } else {
                    String reason = "METADATA_UNAVAILABLE: Metadata repository is disabled or unavailable";
                    context.ledger().skipped(context, ArtifactType.MIGRATION, platform,
                            logicalName, "MigrationGenerationService", reason);
                    if (assessment != null) assessment.recordNotEvaluated(logicalName, "SKIPPED", reason);
                }
            }
            return;
        }

        Path migrationDirectory = output.resolve(artifactNamingPolicy.migrationDirectory(platform));
        List<PendingMigration> pending = new ArrayList<>();
        int sourceOrder = 0;

        for (Table desiredTable : schema.tables()) {
            Optional<ValidationIssue> canonicalError = canonicalTableError(validationReport, desiredTable);
            if (canonicalError.isPresent()) {
                blockCanonicalMigration(schema, desiredTable, platform, context, canonicalError.get());
                if (assessment != null) assessment.recordNotEvaluated(
                        tableSchema(schema, desiredTable) + "." + desiredTable.qualifiedName().name().value(),
                        "BLOCKED", "CANONICAL_VALIDATION_ERROR: " + canonicalError.get().code());
                sourceOrder++;
                continue;
            }
            // Dialect/DDL-scoped findings must not suppress a computable metadata diff.
            // Their execution block is applied AFTER the plan has recorded parity.
            String unsupported = migrationRenderSafetyBlockReason(validationReport, desiredTable,
                    EaDialectExpressionGuard.tableBlockReason(platform, desiredTable));

            String schemaName = desiredTable.qualifiedName().schemaName()
                    .map(identifier -> identifier.value())
                    .orElse(schema.name().value());
            String tableName = desiredTable.qualifiedName().name().value();

            var liveTable = repository.findTable(schemaName, tableName);
            if (!repository.available()) {
                LOGGER.warn("[{}] Migration metadata connection unavailable; remaining migration artifacts will be skipped.",
                        platform.name());
                markRemainingSkipped(schema, desiredTable, platform, context, validationReport, assessment);
                break;
            }
            if (liveTable.isEmpty()) {
                LOGGER.debug("[{}] Migration skipped; live table not found: {}.{}",
                        platform.name(), schemaName, tableName);
                String reason = "LIVE_TABLE_NOT_FOUND: Live table was not found";
                if (unsupported != null) {
                    reason = "MIGRATION_BLOCKED: " + unsupported;
                    context.ledger().blocked(context, ArtifactType.MIGRATION, platform,
                            schemaName + "." + tableName, "MigrationGenerationService", reason);
                } else {
                    context.ledger().skipped(context, ArtifactType.MIGRATION, platform,
                            schemaName + "." + tableName, "MigrationGenerationService", reason);
                }
                if (assessment != null) assessment.recordMissing(schemaName + "." + tableName,
                        unsupported != null ? "BLOCKED" : "SKIPPED", reason);
                sourceOrder++;
                continue;
            }

            TableMigrationPlan plan;
            try {
                plan = migrationGenerationService.plan(platform, liveTable.get(), desiredTable);
            } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException exception) {
                String reason = unsupported == null
                        ? migrationRenderBlockReason(exception)
                        : "MIGRATION_BLOCKED: " + unsupported;
                context.ledger().blocked(context, ArtifactType.MIGRATION, platform,
                        schemaName + "." + tableName, "MigrationGenerationService", reason);
                if (assessment != null) assessment.recordNotEvaluated(schemaName + "." + tableName,
                        "BLOCKED", reason + "; PARITY_DIFF_ERROR: " + migrationRenderBlockReason(exception));
                sourceOrder++;
                continue;
            }
            if (unsupported != null) {
                String reason = "MIGRATION_BLOCKED: " + unsupported;
                context.ledger().blocked(context, ArtifactType.MIGRATION, platform,
                        schemaName + "." + tableName, "MigrationGenerationService", reason);
                if (assessment != null) assessment.recordPlan(schemaName + "." + tableName,
                        plan, "BLOCKED", reason);
                if (controlWriter != null) controlWriter.write(output, context, plan,
                        "BLOCKED", reason, "", null, migrationControls);
                sourceOrder++;
                continue;
            }
            if (plan.empty()) {
                LOGGER.info("[{}] Migration not required; live table already matches desired columns: {}.{}",
                        platform.name(), schemaName, tableName);
                String reason = "NO_SCHEMA_DIFF: Live table already matches desired schema";
                context.ledger().skipped(context, ArtifactType.MIGRATION, platform,
                        schemaName + "." + tableName, "MigrationGenerationService", reason);
                if (assessment != null) assessment.recordPlan(schemaName + "." + tableName,
                        plan, "SKIPPED", reason);
                sourceOrder++;
                continue;
            }
            pending.add(new PendingMigration(plan, schemaName, tableName, sourceOrder++));
        }

        // Flyway applies files by version, not by filesystem write order. Generate file names only
        // after sorting so Oracle name-only RENAME migrations release legacy/collapsed names before
        // later ADD migrations can claim those names in other tables. Stable source order is retained
        // within each priority bucket.
        pending.sort(Comparator
                .comparingInt((PendingMigration item) -> containsRename(item.plan()) ? 0 : 1)
                .thenComparingInt(PendingMigration::sourceOrder));

        for (PendingMigration item : pending) {
            // EA Oracle migrations are NEVER published into a Flyway-executable directory
            // when the unified plan requires DBA approval. There is intentionally no
            // REST/CLI toggle to bypass this gate: a separately governed release workflow
            // must be designed before approvals can authorize executable artifacts.
            if (controlWriter != null && platform == DatabasePlatform.ORACLE
                    && (item.plan().count(com.behsazan.schemaforge.migration.MigrationRisk.REVIEW) > 0
                    || item.plan().count(com.behsazan.schemaforge.migration.MigrationRisk.DESTRUCTIVE) > 0)) {
                String reason = "MIGRATION_APPROVAL_REQUIRED: REVIEW="
                        + item.plan().count(com.behsazan.schemaforge.migration.MigrationRisk.REVIEW)
                        + "; DESTRUCTIVE="
                        + item.plan().count(com.behsazan.schemaforge.migration.MigrationRisk.DESTRUCTIVE)
                        + "; NO_FLYWAY_SQL_RELEASED";
                String proposal = "";
                try {
                    // Advisory text only. The Review writer comments EVERY line, including
                    // any SQL that another renderer could otherwise make executable.
                    proposal = migrationGenerationService.generate(
                            item.plan(), MigrationRenderOptions.safeDefaults()).sql();
                } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException exception) {
                    reason += "; REVIEW_RENDER_UNAVAILABLE: " + migrationRenderBlockReason(exception);
                }
                context.ledger().blocked(context, ArtifactType.MIGRATION, platform,
                        item.schemaName() + "." + item.tableName(),
                        "MigrationApprovalGate", reason);
                if (assessment != null) assessment.recordPlan(
                        item.schemaName() + "." + item.tableName(), item.plan(), "BLOCKED", reason);
                controlWriter.write(output, context, item.plan(),
                        "BLOCKED", reason, "", proposal, migrationControls);
                continue;
            }
            MigrationArtifact artifact;
            try {
                artifact = migrationGenerationService.generate(
                        item.plan(), MigrationRenderOptions.safeDefaults());
            } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException exception) {
                blockMigrationRender(platform, context, item.schemaName(), item.tableName(), exception);
                if (assessment != null) assessment.recordPlan(
                        item.schemaName() + "." + item.tableName(), item.plan(),
                        "BLOCKED", migrationRenderBlockReason(exception));
                if (controlWriter != null) controlWriter.write(output, context, item.plan(),
                        "BLOCKED", migrationRenderBlockReason(exception), "", null, migrationControls);
                continue;
            }
            Path written = migrationFileWriter.write(migrationDirectory, artifact);
            context.ledger().generated(context, ArtifactType.MIGRATION, platform,
                    item.schemaName() + "." + item.tableName(), ArtifactPaths.relative(output, written),
                    "application/sql", "MigrationGenerationService");
            if (assessment != null) assessment.recordPlan(
                    item.schemaName() + "." + item.tableName(), item.plan(), "GENERATED", "");
            if (controlWriter != null) controlWriter.write(output, context, item.plan(),
                    "GENERATED", "", ArtifactPaths.relative(output, written),
                    artifact.sql(), migrationControls);
            LOGGER.info("[{}] Flyway migration generated: {}",
                    platform.name(), output.relativize(written));
        }
    }

    private static void blockMigrationRender(
            DatabasePlatform platform,
            ArtifactGenerationContext context,
            String schemaName,
            String tableName,
            RuntimeException exception) {
        context.ledger().blocked(context, ArtifactType.MIGRATION, platform,
                schemaName + "." + tableName, "MigrationGenerationService",
                migrationRenderBlockReason(exception));
    }

    private static String migrationRenderBlockReason(RuntimeException exception) {
        String detail = exception.getMessage() == null ? exception.getClass().getSimpleName()
                : exception.getMessage().replace('\r', ' ').replace('\n', ' ');
        return "MIGRATION_BLOCKED: DIALECT_RENDER_REJECTED: " + detail;
    }

    private static Optional<ValidationIssue> canonicalTableError(
            ValidationReport report, Table table) {
        if (report == null) {
            return Optional.empty();
        }
        String tablePath = "tables." + table.qualifiedName().name().value();
        return report.issues().stream()
                .filter(issue -> "ERROR".equalsIgnoreCase(issue.severity()))
                .filter(issue -> !isRenderScopedIssue(issue))
                .filter(issue -> isIssueForTable(issue, tablePath))
                .findFirst();
    }

    /** Dialect/DDL render blockers prevent SQL but must not masquerade as a broken canonical model. */
    private static boolean isRenderScopedIssue(ValidationIssue issue) {
        return "EXPRESSION_DIALECT_UNSUPPORTED".equals(issue.code())
                || "DDL_PREFLIGHT_BLOCKED".equals(issue.code())
                || "DDL_RENDER_REJECTED".equals(issue.code());
    }

    private static boolean isIssueForTable(ValidationIssue issue, String tablePath) {
        return issue.path() != null
                && (issue.path().equals(tablePath) || issue.path().startsWith(tablePath + "."));
    }

    /** Rendering findings are applied only after the live schema difference is assessed. */
    private static String migrationRenderSafetyBlockReason(
            ValidationReport report, Table table, String dialectReason) {
        if (dialectReason != null) return dialectReason;
        if (report == null) return null;
        String tablePath = "tables." + table.qualifiedName().name().value();
        return report.issues().stream()
                .filter(issue -> "ERROR".equalsIgnoreCase(issue.severity()))
                .filter(MigrationArtifactProducer::isRenderScopedIssue)
                .filter(issue -> isIssueForTable(issue, tablePath))
                .findFirst()
                .map(issue -> issue.code() + ": " + issue.message())
                .orElse(null);
    }

    private static void blockCanonicalMigration(
            DatabaseSchema schema,
            Table table,
            DatabasePlatform platform,
            ArtifactGenerationContext context,
            ValidationIssue issue) {
        context.ledger().blocked(
                context,
                ArtifactType.MIGRATION,
                platform,
                tableSchema(schema, table) + "." + table.qualifiedName().name().value(),
                "MigrationGenerationService",
                "MIGRATION_BLOCKED: CANONICAL_VALIDATION_ERROR " + issue.code()
                        + ": " + issue.message());
    }

    private static boolean containsRename(TableMigrationPlan plan) {
        return plan.objectChanges().stream()
                .anyMatch(change -> change.kind() == TableObjectChangeKind.RENAME);
    }

    private record PendingMigration(
            TableMigrationPlan plan, String schemaName, String tableName, int sourceOrder) { }

    private static void markRemainingSkipped(
            DatabaseSchema schema,
            Table currentTable,
            DatabasePlatform platform,
            ArtifactGenerationContext context,
            ValidationReport validationReport,
            SchemaParityAssessment assessment) {
        boolean currentReached = false;
        for (Table table : schema.tables()) {
            if (table == currentTable) {
                currentReached = true;
            }
            if (!currentReached) {
                continue;
            }
            Optional<ValidationIssue> canonicalError = canonicalTableError(validationReport, table);
            String logicalName = tableSchema(schema, table) + "." + table.qualifiedName().name().value();
            String renderBlock = migrationRenderSafetyBlockReason(validationReport, table,
                    EaDialectExpressionGuard.tableBlockReason(platform, table));
            if (canonicalError.isPresent()) {
                blockCanonicalMigration(schema, table, platform, context, canonicalError.get());
                if (assessment != null) assessment.recordNotEvaluated(logicalName, "BLOCKED",
                        "CANONICAL_VALIDATION_ERROR: " + canonicalError.get().code());
            } else if (renderBlock != null) {
                String reason = "MIGRATION_BLOCKED: " + renderBlock + "; METADATA_UNAVAILABLE";
                context.ledger().blocked(context, ArtifactType.MIGRATION, platform,
                        logicalName, "MigrationGenerationService", reason);
                if (assessment != null) assessment.recordNotEvaluated(logicalName, "BLOCKED", reason);
            } else {
                String reason = "METADATA_UNAVAILABLE: Metadata connection became unavailable";
                context.ledger().skipped(context, ArtifactType.MIGRATION, platform,
                        logicalName, "MigrationGenerationService", reason);
                if (assessment != null) assessment.recordNotEvaluated(logicalName, "SKIPPED", reason);
            }
        }
    }

    private static String tableSchema(DatabaseSchema schema, Table table) {
        return table.qualifiedName().schemaName()
                .map(identifier -> identifier.value())
                .orElse(schema.name().value());
    }
}
