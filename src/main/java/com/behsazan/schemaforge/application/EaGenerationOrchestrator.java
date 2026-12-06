package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactNamingPolicy;
import com.behsazan.schemaforge.artifact.ArtifactPaths;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.glossary.GlossaryDdlHints;
import com.behsazan.schemaforge.glossary.GlossaryReportWriter;
import com.behsazan.schemaforge.performance.EaPerformanceDiagnostics;
import com.behsazan.schemaforge.artifact.manifest.ArtifactManifest;
import com.behsazan.schemaforge.artifact.manifest.ArtifactManifestAssembler;
import com.behsazan.schemaforge.artifact.manifest.ArtifactManifestWriter;
import com.behsazan.schemaforge.config.EaImportProperties;
import com.behsazan.schemaforge.dialect.Dialect;
import com.behsazan.schemaforge.dialect.NumericMappingStrategy;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.ForeignKey;
import com.behsazan.schemaforge.domain.model.Sequence;
import com.behsazan.schemaforge.domain.model.Table;
import com.behsazan.schemaforge.domain.valueobject.DefaultValue;
import com.behsazan.schemaforge.deployment.DialectForeignKeyCompatibilityIssue;
import com.behsazan.schemaforge.deployment.DialectForeignKeyCompatibilityValidator;
import com.behsazan.schemaforge.deployment.IntegratedSchemaDeploymentPlan;
import com.behsazan.schemaforge.deployment.IntegratedSchemaDeploymentPlanner;
import com.behsazan.schemaforge.deployment.IntegratedSqlRenderer;
import com.behsazan.schemaforge.deployment.IntegratedSqlScript;
import com.behsazan.schemaforge.generation.DdlGenerator;
import com.behsazan.schemaforge.validation.constraint.CheckConstraintReferenceAnalyzer;
import com.behsazan.schemaforge.validation.constraint.JsonCheckPredicate;
import com.behsazan.schemaforge.generation.issue.SqlIssueCatalog;
import com.behsazan.schemaforge.metadata.repository.FailureIsolatingMetadataRepository;
import com.behsazan.schemaforge.metadata.repository.MetadataRepository;
import com.behsazan.schemaforge.metadata.repository.MetadataRepositoryResolver;
import com.behsazan.schemaforge.metadata.validation.MetadataComparisonResult;
import com.behsazan.schemaforge.metadata.validation.MetadataComparisonValidator;
import com.behsazan.schemaforge.specification.json.JsonExporter;
import com.behsazan.schemaforge.specification.parser.ea.EnterpriseArchitectXmlParser;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import com.behsazan.schemaforge.validation.mariadb.MariaDbDdlSanityChecker;
import com.behsazan.schemaforge.validation.oracle.OracleDdlSanityChecker;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Orchestrates Enterprise Architect XML/XMI preparation and multi-table artifact generation.
 *
 * <p>The EA parser, schema preparation, DBMS generators, metadata comparison, migration, CRUD,
 * diagram, naming, manifest and Ledger contracts are unchanged. This class only moves the existing
 * EA workflow out of the REST-facing facade.</p>
 */
public final class EaGenerationOrchestrator {
    private static final String LEGACY_RUN_SCRIPT_PRODUCER = "SchemaForgeApiService";

    private final SchemaPreparationService preparationService;
    private final MetadataRepositoryResolver metadataRepositoryResolver;
    private final EaImportProperties eaImportProperties;
    private final ArtifactManifestWriter artifactManifestWriter;
    private final ArtifactNamingPolicy artifactNamingPolicy;
    private final ArtifactPackageBuilder artifactPackageBuilder;
    private final DiagramArtifactProducer diagramArtifactProducer;
    private final MigrationArtifactProducer migrationArtifactProducer;
    private final ComparisonArtifactProducer comparisonArtifactProducer;
    private final CrudArtifactProducer crudArtifactProducer;
    private final OracleDdlSanityChecker oracleDdlSanityChecker;
    private final MariaDbDdlSanityChecker mariaDbDdlSanityChecker = new MariaDbDdlSanityChecker();
    private final DialectForeignKeyCompatibilityValidator foreignKeyCompatibilityValidator =
            new DialectForeignKeyCompatibilityValidator();
    private final NumericMappingStrategy numericMappingStrategy;
    private final GenerationSummaryReportWriter generationSummaryReportWriter;
    private final GlossaryReportWriter glossaryReportWriter;

    public EaGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            EaImportProperties eaImportProperties,
            ArtifactManifestWriter artifactManifestWriter,
            ArtifactNamingPolicy artifactNamingPolicy,
            ArtifactPackageBuilder artifactPackageBuilder,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            OracleDdlSanityChecker oracleDdlSanityChecker) {
        this(preparationService, metadataRepositoryResolver, eaImportProperties, artifactManifestWriter,
                artifactNamingPolicy, artifactPackageBuilder, diagramArtifactProducer, migrationArtifactProducer,
                comparisonArtifactProducer, crudArtifactProducer, oracleDdlSanityChecker,
                DialectFactory.configuredNumericMappingStrategy());
    }

    public EaGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            EaImportProperties eaImportProperties,
            ArtifactManifestWriter artifactManifestWriter,
            ArtifactNamingPolicy artifactNamingPolicy,
            ArtifactPackageBuilder artifactPackageBuilder,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            OracleDdlSanityChecker oracleDdlSanityChecker,
            NumericMappingStrategy numericMappingStrategy) {
        this(preparationService, metadataRepositoryResolver, eaImportProperties, artifactManifestWriter,
                artifactNamingPolicy, artifactPackageBuilder, diagramArtifactProducer, migrationArtifactProducer,
                comparisonArtifactProducer, crudArtifactProducer, oracleDdlSanityChecker,
                numericMappingStrategy, null);
    }

    public EaGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            EaImportProperties eaImportProperties,
            ArtifactManifestWriter artifactManifestWriter,
            ArtifactNamingPolicy artifactNamingPolicy,
            ArtifactPackageBuilder artifactPackageBuilder,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            OracleDdlSanityChecker oracleDdlSanityChecker,
            NumericMappingStrategy numericMappingStrategy,
            GlossaryReportWriter glossaryReportWriter) {
        this.glossaryReportWriter = glossaryReportWriter;
        this.preparationService = Objects.requireNonNull(preparationService, "preparationService must not be null");
        this.metadataRepositoryResolver = Objects.requireNonNull(
                metadataRepositoryResolver, "metadataRepositoryResolver must not be null");
        this.eaImportProperties = Objects.requireNonNull(eaImportProperties, "eaImportProperties must not be null");
        this.artifactManifestWriter = Objects.requireNonNull(
                artifactManifestWriter, "artifactManifestWriter must not be null");
        this.artifactNamingPolicy = Objects.requireNonNull(
                artifactNamingPolicy, "artifactNamingPolicy must not be null");
        this.artifactPackageBuilder = Objects.requireNonNull(
                artifactPackageBuilder, "artifactPackageBuilder must not be null");
        this.diagramArtifactProducer = Objects.requireNonNull(
                diagramArtifactProducer, "diagramArtifactProducer must not be null");
        this.migrationArtifactProducer = Objects.requireNonNull(
                migrationArtifactProducer, "migrationArtifactProducer must not be null");
        this.comparisonArtifactProducer = Objects.requireNonNull(
                comparisonArtifactProducer, "comparisonArtifactProducer must not be null");
        this.crudArtifactProducer = Objects.requireNonNull(
                crudArtifactProducer, "crudArtifactProducer must not be null");
        this.oracleDdlSanityChecker = Objects.requireNonNull(
                oracleDdlSanityChecker, "oracleDdlSanityChecker must not be null");
        this.numericMappingStrategy = Objects.requireNonNull(
                numericMappingStrategy, "numericMappingStrategy must not be null");
        this.generationSummaryReportWriter = new GenerationSummaryReportWriter(this.artifactNamingPolicy);
    }

    /** Parses and prepares an EA XML/XMI input while preserving the existing schema resolution policy. */
    public PreparedSchema prepare(
            MultipartFile file,
            String sourceName,
            String schemaName) throws IOException {
        return prepare(file, sourceName, schemaName, null, null);
    }

    public PreparedSchema prepare(
            MultipartFile file,
            String sourceName,
            String schemaName,
            AuditGenerationOptions auditOptions) throws IOException {
        return prepare(file, sourceName, schemaName, auditOptions, null);
    }

    /**
     * Parses an EA model using explicit identity evidence by default. A request-level
     * override can re-enable the historical PK-to-identity inference when required.
     */
    public PreparedSchema prepare(
            MultipartFile file,
            String sourceName,
            String schemaName,
            AuditGenerationOptions auditOptions,
            Boolean primaryKeyAsIdentity) throws IOException {
        return prepare(
                file, sourceName, schemaName, auditOptions, primaryKeyAsIdentity, TimestampSemantics.SOURCE);
    }

    public PreparedSchema prepare(
            MultipartFile file,
            String sourceName,
            String schemaName,
            AuditGenerationOptions auditOptions,
            Boolean primaryKeyAsIdentity,
            TimestampSemantics timestampSemantics) throws IOException {
        Objects.requireNonNull(file, "file must not be null");
        Objects.requireNonNull(sourceName, "sourceName must not be null");
        Objects.requireNonNull(timestampSemantics, "timestampSemantics must not be null");
        long started = System.nanoTime();
        boolean inferPrimaryKeyIdentity = primaryKeyAsIdentity != null
                ? primaryKeyAsIdentity
                : eaImportProperties.isPrimaryKeyAsIdentity();
        DatabaseSchema parsed;
        try (InputStream inputStream = file.getInputStream()) {
            parsed = new EnterpriseArchitectXmlParser(
                    eaImportProperties.getDefaultSchema(), inferPrimaryKeyIdentity)
                    .parse(sourceName, inputStream, schemaName);
        }
        long parsedAt = System.nanoTime();
        PreparedSchema prepared = auditOptions == null
                ? preparationService.prepare(parsed, timestampSemantics)
                : preparationService.prepare(parsed, auditOptions, timestampSemantics);
        long finished = System.nanoTime();
        if (EaPerformanceDiagnostics.enabled()) {
            EaPerformanceDiagnostics.log("prepare", "file=" + EaPerformanceDiagnostics.safeLabel(sourceName)
                    + " parser_ms=" + EaPerformanceDiagnostics.millis(parsedAt - started)
                    + " validation_enrichment_ms=" + EaPerformanceDiagnostics.millis(finished - parsedAt)
                    + " total_ms=" + EaPerformanceDiagnostics.millis(finished - started)
                    + " tables=" + prepared.schema().tables().size());
        }
        return prepared;
    }

    /** Generates and packages all established EA artifacts for an already prepared schema. */
    public byte[] generate(
            PreparedSchema prepared,
            String baseName,
            ArtifactGenerationContext context) throws IOException {
        return generate(prepared, baseName, context, null);
    }

    public byte[] generate(
            PreparedSchema prepared,
            String baseName,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions) throws IOException {
        return generate(prepared, baseName, context, auditOptions, Set.of(DatabasePlatform.values()));
    }

    public byte[] generate(
            PreparedSchema prepared,
            String baseName,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions,
            Set<DatabasePlatform> platforms) throws IOException {
        return generate(
                prepared, baseName, context, auditOptions, platforms, TimestampSemantics.SOURCE);
    }

    public byte[] generate(
            PreparedSchema prepared,
            String baseName,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions,
            Set<DatabasePlatform> platforms,
            TimestampSemantics timestampSemantics) throws IOException {
        Objects.requireNonNull(prepared, "prepared must not be null");
        Objects.requireNonNull(baseName, "baseName must not be null");
        Objects.requireNonNull(context, "context must not be null");
        Objects.requireNonNull(platforms, "platforms must not be null");
        Objects.requireNonNull(timestampSemantics, "timestampSemantics must not be null");
        if (platforms.isEmpty()) {
            throw new IllegalArgumentException("At least one database platform must be selected");
        }

        long started = System.nanoTime();
        Path work = Files.createTempDirectory("schemaforge-ea-");
        try {
            Path output = Files.createDirectories(work.resolve("output"));
            long outputStart = System.nanoTime();
            writeEaPerTableOutputs(
                    prepared, output, baseName, context, auditOptions, platforms, timestampSemantics);
            long outputEnd = System.nanoTime();
            byte[] archive = artifactPackageBuilder.zipDirectory(output);
            long zipEnd = System.nanoTime();
            if (EaPerformanceDiagnostics.enabled()) {
                EaPerformanceDiagnostics.log("package", "generationId=" + context.generationId()
                        + " write_artifacts_ms=" + EaPerformanceDiagnostics.millis(outputEnd - outputStart)
                        + " zip_ms=" + EaPerformanceDiagnostics.millis(zipEnd - outputEnd)
                        + " total_ms=" + EaPerformanceDiagnostics.millis(zipEnd - started)
                        + " zip_bytes=" + archive.length);
            }
            return archive;
        } finally {
            long cleanupStart = System.nanoTime();
            artifactPackageBuilder.deleteRecursively(work);
            if (EaPerformanceDiagnostics.enabled()) {
                EaPerformanceDiagnostics.log("cleanup", "generationId=" + context.generationId()
                        + " cleanup_ms=" + EaPerformanceDiagnostics.millis(System.nanoTime() - cleanupStart)
                        + " total_generation_ms=" + EaPerformanceDiagnostics.millis(System.nanoTime() - started));
            }
        }
    }

    private void writeEaPerTableOutputs(
            PreparedSchema prepared,
            Path output,
            String baseName,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions,
            Set<DatabasePlatform> platforms,
            TimestampSemantics timestampSemantics) throws IOException {
        DatabaseSchema schema = prepared.schema();
        ValidationReport report = prepared.validationReport();
        List<ValidationIssue> jsonIssues = new ArrayList<>(report.issues());
        String timestamp = context.generationTimestamp();
        GlossaryDdlHints ddlHints = glossaryReportWriter == null ? null : glossaryReportWriter.ddlHints();

        long outputStarted = System.nanoTime();
        DependencyOrder dependencyOrder = dependencyOrder(schema.tables());
        Map<DatabasePlatform, MetadataRepository> requestRepositories = new EnumMap<>(DatabasePlatform.class);
        Set<DatabasePlatform> ddlSafeCrudPlatforms = java.util.EnumSet.copyOf(platforms);
        Map<DatabasePlatform, SchemaParityAssessment> parityAssessments = new EnumMap<>(DatabasePlatform.class);
        Map<DatabasePlatform, MigrationControlAssessment> migrationControlAssessments =
                new EnumMap<>(DatabasePlatform.class);
        Map<DatabasePlatform, OracleDialectPreflight.Result> oraclePreflights = new EnumMap<>(DatabasePlatform.class);
        SchemaParityReportWriter parityReportWriter = new SchemaParityReportWriter();

        for (DatabasePlatform platform : DatabasePlatform.values()) {
            if (!platforms.contains(platform)) {
                continue;
            }
            long platformStarted = System.nanoTime();
            // This independent, model-only Oracle validation runs before DDL rendering and
            // metadata diff. Its evidence is retained even if SQL generation is later blocked.
            OracleDialectPreflight.Result oraclePreflight = null;
            if (platform == DatabasePlatform.ORACLE) {
                oraclePreflight = OracleDialectPreflight.validate(schema);
                oraclePreflights.put(platform, oraclePreflight);
                new OracleDialectPreflightReportWriter().write(output, context, oraclePreflight);
            }
            Dialect dialect = DialectFactory.create(platform, numericMappingStrategy);
            MetadataRepository repository = FailureIsolatingMetadataRepository.wrap(
                    platform, metadataRepositoryResolver.resolve(platform));
            requestRepositories.put(platform, repository);
            MetadataComparisonResult metadata = new MetadataComparisonValidator(dialect, repository, false).validate(schema);
            long metadataFinished = System.nanoTime();
            comparisonArtifactProducer.preloadLiveTables(schema, repository, metadata);
            long preloadFinished = System.nanoTime();
            metadata.issues().stream()
                    .map(issue -> new ValidationIssue(
                            issue.severity(),
                            issue.code(),
                            "dialects." + platform.commandLineName() + "." + issue.path(),
                            "[" + platform.name() + "] " + issue.message()))
                    .forEach(jsonIssues::add);

            List<ValidationIssue> platformSafetyIssues = new InputSqlSafetyValidator()
                    .validate(platform, dialect, schema);
            jsonIssues.addAll(platformSafetyIssues);
            ValidationReport platformReport = InputSqlSafetyValidator.merge(report, platformSafetyIssues);
            List<ValidationIssue> blockedTableDdlFindings = new ArrayList<>();

            long ddlNanos = 0;
            long comparisonNanos = 0;
            for (Table table : schema.tables()) {
                long ddlStarted = System.nanoTime();
                ValidationReport tableReport = validationForTable(platformReport, table);
                String tableBlockReason = canonicalTableValidationBlockReason(tableReport);
                if (tableBlockReason == null && oraclePreflight != null) {
                    String reason = oraclePreflight.firstBlockReason(table);
                    if (reason != null) tableBlockReason = "PER_TABLE_DDL_BLOCKED: " + reason;
                }
                if (tableBlockReason == null) {
                    tableBlockReason = EaDialectExpressionGuard.tableBlockReason(platform, table);
                }
                if (tableBlockReason == null) {
                    List<DialectForeignKeyCompatibilityIssue> perTableCompatibilityIssues =
                            foreignKeyCompatibilityValidator.validateTable(schema, table, dialect);
                    tableBlockReason = perTableCompatibilityIssues.isEmpty()
                            ? dialectTableValidationBlockReason(platform, dialect, table)
                            : foreignKeyCompatibilityBlockReason(perTableCompatibilityIssues.getFirst());
                }

                if (tableBlockReason == null) {
                    DatabaseSchema tableSchema = singleTableSchema(schema, table);
                    MetadataComparisonResult tableMetadata = metadataForTable(metadata, table);
                    try {
                        String sql = new DdlGenerator(dialect, schema).withGlossaryHints(ddlHints)
                                .generate(tableSchema, tableReport, tableMetadata);
                        Path ddlRelativePath = artifactNamingPolicy.ddlRelativePath(
                                eaArtifactBaseName(schema, table, platform), platform, timestamp);
                        String sqlFileName = ddlRelativePath.getFileName().toString();
                        requireValidDdl(platform, sql, sqlFileName);
                        Path ddlPath = output.resolve(ddlRelativePath);
                        Files.createDirectories(ddlPath.getParent());
                        Files.writeString(ddlPath, sql, StandardCharsets.UTF_8);
                        context.ledger().generated(context, ArtifactType.DDL, platform,
                                tableSchema(schema, table) + "." + table.qualifiedName().name().value(),
                                ArtifactPaths.relative(output, ddlPath), "application/sql", "DdlGenerator");
                    } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException exception) {
                        // An unsupported renderer is a scoped artifact blocker, not an
                        // invalid upload. Keep other DBMS/table artifacts and diagnostics.
                        String renderBlockReason = ddlRenderBlockReason(platform, exception);
                        context.ledger().blocked(
                                context, ArtifactType.DDL, platform,
                                tableSchema(schema, table) + "." + table.qualifiedName().name().value(),
                                "DdlGenerator",
                                renderBlockReason);
                        blockedTableDdlFindings.add(new ValidationIssue(
                                "ERROR", "DDL_RENDER_REJECTED", "tables." + table.qualifiedName().name().value(),
                                renderBlockReason));
                    }
                } else {
                    context.ledger().blocked(
                            context, ArtifactType.DDL, platform,
                            tableSchema(schema, table) + "." + table.qualifiedName().name().value(),
                            "DdlGenerator",
                            tableBlockReason);
                    blockedTableDdlFindings.add(new ValidationIssue(
                            "ERROR", "DDL_PREFLIGHT_BLOCKED", "tables." + table.qualifiedName().name().value(),
                            tableBlockReason));
                }

                long ddlFinished = System.nanoTime();
                ddlNanos += ddlFinished - ddlStarted;
                comparisonArtifactProducer.writeEaComparisonWorkbook(
                        schema, table, repository, metadata, output, platform, dialect,
                        context, timestamp);
                comparisonNanos += System.nanoTime() - ddlFinished;
            }

            platformReport = InputSqlSafetyValidator.merge(platformReport, blockedTableDdlFindings);
            jsonIssues.addAll(blockedTableDdlFindings);
            List<ValidationIssue> platformBlockers = platformReport.issues().stream()
                    .filter(issue -> "ERROR".equalsIgnoreCase(issue.severity())).toList();
            if (!platformBlockers.isEmpty()) {
                ddlSafeCrudPlatforms.remove(platform);
                new DbaReviewSqlWriter().write(output, context, platform, baseName, platformBlockers);
            }

            long migrationStarted = System.nanoTime();
            // Per-table CREATE and live-table migration SQL both honor canonical fail-closed
            // validation. Dialect-specific compatibility remains an additional CREATE-DDL gate.
            SchemaParityAssessment parity = new SchemaParityAssessment(platform, schema.tables().size());
            MigrationControlAssessment migrationControls = new MigrationControlAssessment(platform);
            migrationArtifactProducer.writeMigrationArtifacts(
                    schema, repository, output, platform, context, platformReport, parity, migrationControls);
            migrationControlAssessments.put(platform, migrationControls);
            parityAssessments.put(platform, parity);
            // Never suppress known drift because a dialect blocked executable migration SQL.
            // Review SQL is comment-only and lives outside the Flyway migration directory.
            parityReportWriter.write(output, context, parity);
            long migrationFinished = System.nanoTime();
            writeEaRunAll(schema, platformReport, platform, dependencyOrder, baseName, timestamp, output, context, ddlHints);
            long platformFinished = System.nanoTime();
            if (EaPerformanceDiagnostics.enabled()) {
                EaPerformanceDiagnostics.log("platform", "generationId=" + context.generationId()
                        + " dbms=" + platform.name()
                        + " metadata_ms=" + EaPerformanceDiagnostics.millis(metadataFinished - platformStarted)
                        + " preload_ms=" + EaPerformanceDiagnostics.millis(preloadFinished - metadataFinished)
                        + " ddl_ms=" + EaPerformanceDiagnostics.millis(ddlNanos)
                        + " comparison_ms=" + EaPerformanceDiagnostics.millis(comparisonNanos)
                        + " migration_ms=" + EaPerformanceDiagnostics.millis(migrationFinished - migrationStarted)
                        + " run_all_ms=" + EaPerformanceDiagnostics.millis(platformFinished - migrationFinished)
                        + " total_ms=" + EaPerformanceDiagnostics.millis(platformFinished - platformStarted)
                        + " tables=" + schema.tables().size());
            }
        }

        long platformLoopsFinished = System.nanoTime();
        crudArtifactProducer.writeMetadataCrudArtifacts(
                schema, output, baseName, timestamp, context, ddlSafeCrudPlatforms, requestRepositories);
        long crudFinished = System.nanoTime();
        diagramArtifactProducer.writeMermaidArtifact(schema, output, baseName, timestamp, context);
        diagramArtifactProducer.writeGraphvizArtifact(schema, output, baseName, timestamp, context);
        diagramArtifactProducer.writeConceptualErdArtifacts(schema, output, baseName, timestamp, context);
        long diagramsFinished = System.nanoTime();

        ValidationReport preliminaryJsonReport = new ValidationReport(
                jsonIssues.stream().noneMatch(issue -> "ERROR".equalsIgnoreCase(issue.severity())),
                jsonIssues);
        List<ValidationIssue> completeJsonIssues = SqlIssueCatalog.from(schema, preliminaryJsonReport).all();
        ValidationReport jsonReport = new ValidationReport(
                completeJsonIssues.stream().noneMatch(issue -> "ERROR".equalsIgnoreCase(issue.severity())),
                completeJsonIssues);
        Path modelPath = output.resolve(artifactNamingPolicy.canonicalJsonRelativePath(baseName, timestamp));
        Files.createDirectories(modelPath.getParent());
        new JsonExporter().write(modelPath, schema, jsonReport);
        context.ledger().generated(context, ArtifactType.CANONICAL_JSON, null,
                baseName, ArtifactPaths.relative(output, modelPath),
                "application/json", "JsonExporter");
        long canonicalFinished = System.nanoTime();

        ArtifactManifest.EnterpriseArchitectExtension eaExtension =
                new ArtifactManifest.EnterpriseArchitectExtension(
                        dependencyOrder.tables().stream()
                                .map(table -> table.qualifiedName().toString()).toList(),
                        dependencyOrder.cyclicTables().stream()
                                .map(table -> table.qualifiedName().toString()).toList());
        Map<String, Object> manifestExtensions = new LinkedHashMap<>();
        manifestExtensions.put("enterpriseArchitect", eaExtension);
        Map<String, Object> generationOptions = new LinkedHashMap<>();
        generationOptions.put("numericMapping", Map.of("strategy", numericMappingStrategy.name()));
        generationOptions.put("platforms", DatabasePlatform.values().length == platforms.size()
                ? List.of("all")
                : DatabasePlatform.valuesAsList(platforms));
        generationOptions.put("timestampSemantics", timestampSemantics.requestValue());
        if (auditOptions != null) {
            generationOptions.put("audit", auditOptions.manifestValue());
        }
        manifestExtensions.put("generationOptions", generationOptions);
        // Constraint-level coverage is separate from artifactOutcomes (which counts files).
        // A successfully generated Db2 DDL artifact may still contain explicit unsupported
        // CHECK-JSON-001 entries, so do not present artifact success as SQL parity.
        manifestExtensions.put("ddlConstraintCoverage", ddlConstraintCoverage(schema, platforms));
        Map<String, Object> parityByPlatform = new LinkedHashMap<>();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            SchemaParityAssessment parity = parityAssessments.get(platform);
            if (parity != null) parityByPlatform.put(platform.commandLineName(), parity.manifestValue());
        }
        manifestExtensions.put("schemaParity", parityByPlatform);
        Map<String, Object> migrationControlsByPlatform = new LinkedHashMap<>();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            MigrationControlAssessment controls = migrationControlAssessments.get(platform);
            if (controls != null) migrationControlsByPlatform.put(
                    platform.commandLineName(), controls.manifestValue());
        }
        manifestExtensions.put("migrationControls", migrationControlsByPlatform);
        manifestExtensions.put("dialectCompatibility", ddlCompatibilityEvidence(context, platforms));
        Map<String, Object> dialectValidationByPlatform = new LinkedHashMap<>();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            OracleDialectPreflight.Result gate = oraclePreflights.get(platform);
            if (gate != null) dialectValidationByPlatform.put(platform.commandLineName(), gate.manifestValue());
        }
        manifestExtensions.put("dialectValidation", dialectValidationByPlatform);
        generationSummaryReportWriter.write(output, context, List.of(schema), platforms,
                Map.of(), null, parityAssessments, oraclePreflights);
        long summaryFinished = System.nanoTime();

        List<ArtifactManifestAssembler.ModelInput> models = List.of(
                new ArtifactManifestAssembler.ModelInput(context.sourceName(), schema, jsonReport));
        if (glossaryReportWriter != null) glossaryReportWriter.write(output, context, models);
        long glossaryFinished = System.nanoTime();
        artifactManifestWriter.write(output, context, baseName, models, manifestExtensions);
        long manifestFinished = System.nanoTime();
        if (EaPerformanceDiagnostics.enabled()) {
            EaPerformanceDiagnostics.log("artifacts", "generationId=" + context.generationId()
                    + " platforms_ms=" + EaPerformanceDiagnostics.millis(platformLoopsFinished - outputStarted)
                    + " crud_ms=" + EaPerformanceDiagnostics.millis(crudFinished - platformLoopsFinished)
                    + " diagrams_ms=" + EaPerformanceDiagnostics.millis(diagramsFinished - crudFinished)
                    + " canonical_json_ms=" + EaPerformanceDiagnostics.millis(canonicalFinished - diagramsFinished)
                    + " summary_ms=" + EaPerformanceDiagnostics.millis(summaryFinished - canonicalFinished)
                    + " glossary_ms=" + EaPerformanceDiagnostics.millis(glossaryFinished - summaryFinished)
                    + " manifest_ms=" + EaPerformanceDiagnostics.millis(manifestFinished - glossaryFinished)
                    + " total_ms=" + EaPerformanceDiagnostics.millis(manifestFinished - outputStarted));
        }
    }

    /** Reports the dialect gate separately from canonical model validation errors. */
    private static Map<String, Object> ddlCompatibilityEvidence(
            ArtifactGenerationContext context, Set<DatabasePlatform> platforms) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            if (!platforms.contains(platform)) continue;
            List<Map<String, String>> blocked = context.ledger().snapshot().stream()
                    .filter(item -> item.platform() == platform)
                    .filter(item -> item.type() == ArtifactType.DDL)
                    .filter(item -> item.status() == com.behsazan.schemaforge.artifact.ArtifactStatus.BLOCKED)
                    .map(item -> Map.of("table", item.logicalName(), "reason", item.outcomeReason()))
                    .toList();
            result.put(platform.commandLineName(), Map.of(
                    "status", blocked.isEmpty() ? "NO_DETECTED_BLOCKER" : "BLOCKED",
                    "blockedTableCount", blocked.size(),
                    "blockedTables", blocked));
        }
        return result;
    }

    private Map<String, Object> ddlConstraintCoverage(
            DatabaseSchema schema, Set<DatabasePlatform> platforms) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            if (!platforms.contains(platform)) continue;
            Dialect dialect = DialectFactory.create(platform, numericMappingStrategy);
            int declared = 0;
            int renderable = 0;
            int unsupportedJson = 0;
            int unsupportedDialectExpression = 0;
            int unknownColumns = 0;
            for (Table table : schema.tables()) {
                for (var check : table.checkConstraints()) {
                    declared++;
                    if (!CheckConstraintReferenceAnalyzer.unknownColumns(table, check.expression()).isEmpty()) {
                        unknownColumns++;
                    } else if (JsonCheckPredicate.containsJsonPredicate(check.expression())
                            && JsonCheckPredicate.render(dialect, check.expression()).isEmpty()) {
                        unsupportedJson++;
                    } else if (EaDialectExpressionGuard.checkBlockReason(platform, check) != null) {
                        unsupportedDialectExpression++;
                    } else {
                        renderable++;
                    }
                }
            }
            result.put(platform.commandLineName(), Map.of(
                    "declared", declared,
                    "renderable", renderable,
                    "unsupportedJson", unsupportedJson,
                    "unsupportedDialectExpression", unsupportedDialectExpression,
                    "unknownColumnReferences", unknownColumns));
        }
        return result;
    }

    private void requireValidDdl(DatabasePlatform platform, String sql, String source) {
        if (platform == DatabasePlatform.ORACLE) {
            oracleDdlSanityChecker.requireValid(sql, source);
        } else if (platform == DatabasePlatform.MARIADB) {
            mariaDbDdlSanityChecker.requireValid(sql, source);
        }
    }

    private static String foreignKeyCompatibilityBlockReason(
            DialectForeignKeyCompatibilityIssue issue) {
        return "PER_TABLE_DDL_BLOCKED: " + issue.code() + ": " + issue.message();
    }

    private static String canonicalTableValidationBlockReason(ValidationReport tableReport) {
        return tableReport.issues().stream()
                .filter(issue -> "ERROR".equalsIgnoreCase(issue.severity()))
                .findFirst()
                .map(issue -> "PER_TABLE_DDL_BLOCKED: " + issue.code() + ": " + issue.message())
                .orElse(null);
    }

    private static String canonicalRunAllValidationBlockReason(ValidationReport report) {
        List<ValidationIssue> errors = report.issues().stream()
                .filter(issue -> "ERROR".equalsIgnoreCase(issue.severity()))
                .toList();
        if (errors.isEmpty()) {
            return null;
        }
        String codes = errors.stream()
                .map(ValidationIssue::code)
                .filter(Objects::nonNull)
                .distinct()
                .limit(8)
                .collect(java.util.stream.Collectors.joining(","));
        return "RUN_ALL_BLOCKED: CANONICAL_VALIDATION_ERROR"
                + (codes.isBlank() ? "" : " [" + codes + "]")
                + ": source canonical model contains validation error(s); integrated SQL was not emitted.";
    }

    /**
     * Converts DBMS table-capability violations into artifact-level blockers instead of allowing
     * renderer validation exceptions to escape the request boundary. Canonical structural errors
     * are preflighted separately and take precedence before this dialect-specific gate.
     *
     * <p>The dialect remains authoritative for the rule. This preflight only changes orchestration:
     * a table rejected by the selected platform is recorded as BLOCKED and generation continues.
     * The DDL generator still performs the same validation defensively when rendering accepted
     * tables.</p>
     */
    private static String dialectTableValidationBlockReason(
            DatabasePlatform platform, Dialect dialect, Table table) {
        try {
            dialect.validateTable(table);
            return null;
        } catch (IllegalArgumentException | UnsupportedOperationException exception) {
            return "PER_TABLE_DDL_BLOCKED: "
                    + dialectTableValidationCode(platform, exception)
                    + ": " + safeMessage(exception);
        }
    }

    private static String dialectTableValidationCode(
            DatabasePlatform platform, RuntimeException exception) {
        String message = safeMessage(exception).toUpperCase(Locale.ROOT);
        if (platform == DatabasePlatform.MYSQL
                && message.contains("PERMITS ONLY ONE AUTO_INCREMENT COLUMN PER TABLE")) {
            return "MYSQL_MULTIPLE_AUTO_INCREMENT";
        }
        if (platform == DatabasePlatform.MARIADB
                && message.contains("PERMITS ONLY ONE AUTO_INCREMENT COLUMN PER TABLE")) {
            return "MARIADB_MULTIPLE_AUTO_INCREMENT";
        }
        return platform.name() + "_TABLE_VALIDATION";
    }

    private static String ddlRenderBlockReason(
            DatabasePlatform platform, RuntimeException exception) {
        String message = safeMessage(exception);
        String normalized = message.toUpperCase(Locale.ROOT);
        if (platform == DatabasePlatform.DB2_LUW
                && normalized.contains("DOES NOT SUPPORT A LOSSLESS TIMESTAMP WITH TIME ZONE COLUMN MAPPING")) {
            return "PER_TABLE_DDL_BLOCKED: DB2_LUW_TIMESTAMP_WITH_TIME_ZONE_UNSUPPORTED: " + message;
        }
        if (normalized.contains("REGEXP_LIKE") || normalized.contains("REGULAR-EXPRESSION PORTABILITY")) {
            return "PER_TABLE_DDL_BLOCKED: EA_CHECK_DIALECT_UNSUPPORTED: " + message;
        }
        return "PER_TABLE_DDL_BLOCKED: DIALECT_RENDER_REJECTED: " + message;
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank()
                ? exception.getClass().getSimpleName()
                : message.trim();
    }

    private void writeEaRunAll(
            DatabaseSchema schema,
            ValidationReport report,
            DatabasePlatform platform,
            DependencyOrder order,
            String sourceBaseName,
            String timestamp,
            Path artifactRoot,
            ArtifactGenerationContext context,
            GlossaryDdlHints ddlHints) throws IOException {

        Path runAllRelativePath = artifactNamingPolicy.runAllRelativePath(
                sourceBaseName, platform, timestamp);

        String canonicalBlockReason = canonicalRunAllValidationBlockReason(report);
        if (canonicalBlockReason != null) {
            context.ledger().blocked(
                    context, ArtifactType.RUN_SCRIPT, platform, sourceBaseName,
                    LEGACY_RUN_SCRIPT_PRODUCER, canonicalBlockReason);
            return;
        }

        // Do not produce executable integrated SQL when any source-specific
        // CHECK cannot be proven portable for the selected target dialect.
        for (Table table : schema.tables()) {
            String unsupported = EaDialectExpressionGuard.tableBlockReason(platform, table);
            if (unsupported != null) {
                context.ledger().blocked(
                        context, ArtifactType.RUN_SCRIPT, platform, sourceBaseName,
                        LEGACY_RUN_SCRIPT_PRODUCER, "RUN_ALL_BLOCKED: " + unsupported);
                return;
            }
        }

        IntegratedSqlScript integrated;
        String deploymentGuard;
        try {
            IntegratedSchemaDeploymentPlan plan = new IntegratedSchemaDeploymentPlanner().plan(schema);
            Dialect dialect = DialectFactory.create(platform, numericMappingStrategy);
            integrated = new IntegratedSqlRenderer(dialect, ddlHints).render(schema, plan);
            deploymentGuard = dialect.integratedDeploymentGuard();
        } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException exception) {
            context.ledger().blocked(
                    context, ArtifactType.RUN_SCRIPT, platform, sourceBaseName,
                    LEGACY_RUN_SCRIPT_PRODUCER, exception.getMessage());
            return;
        }

        Path runAllPath = artifactRoot.resolve(runAllRelativePath);
        Files.createDirectories(runAllPath.getParent());

        StringBuilder script = new StringBuilder();
        if (deploymentGuard != null && !deploymentGuard.isBlank()) {
            script.append(deploymentGuard).append(System.lineSeparator())
                    .append(System.lineSeparator());
        }
        String comment = "--";
        script.append(comment).append(" SchemaForge EA run-all script").append(System.lineSeparator())
                .append(comment).append(" Schema: ").append(schema.name().value()).append(System.lineSeparator())
                .append(comment).append(" Generated: ").append(timestamp).append(System.lineSeparator())
                .append(comment).append(" Execution policy: all tables/local objects first; all physical foreign keys second.")
                .append(System.lineSeparator());
        // The integrated renderer intentionally omits the per-table warning header.
        // Preserve the full EA import findings here as non-executable SQL comments;
        // canonical JSON remains the authoritative machine-readable issue inventory.
        List<ValidationIssue> eaImportIssues = SqlIssueCatalog.from(schema, report).all().stream()
                .filter(issue -> issue.code() != null && issue.code().startsWith("EA_"))
                .toList();
        if (!eaImportIssues.isEmpty()) {
            script.append(comment).append(" SchemaForge EA import findings (model-wide): ")
                    .append(eaImportIssues.size()).append(System.lineSeparator());
            script.append(comment).append(" These comments report unresolved source issues; they do not certify DDL completeness.")
                    .append(System.lineSeparator());
            for (ValidationIssue issue : eaImportIssues) {
                script.append(comment).append(" [")
                        .append(safeSqlComment(issue.severity())).append("] ")
                        .append(safeSqlComment(issue.code())).append(" [")
                        .append(safeSqlComment(issue.path())).append("]: ")
                        .append(safeSqlComment(issue.message()))
                        .append(System.lineSeparator());
            }
        }
        if (!order.cyclicTables().isEmpty()) {
            script.append(comment)
                    .append(" INFO: true cyclic internal foreign-key members: ")
                    .append(order.cyclicTables().stream()
                            .map(table -> table.qualifiedName().toString())
                            .collect(java.util.stream.Collectors.joining(", ")))
                    .append(System.lineSeparator());
        }

        script.append(comment).append(" Per-table artifacts (reference only):")
                .append(System.lineSeparator());
        for (Table table : order.tables()) {
            Path ddlRelativePath = artifactNamingPolicy.ddlRelativePath(
                    eaArtifactBaseName(schema, table, platform), platform, timestamp);
            String reference = artifactPackageBuilder.normalizePath(
                    runAllPath.getParent().relativize(artifactRoot.resolve(ddlRelativePath)));
            script.append(comment).append("   ").append(reference).append(System.lineSeparator());
        }
        script.append(System.lineSeparator());

        script.append(integrated.combinedSql()).append(System.lineSeparator());

        String sql = script.toString();
        try {
            requireValidDdl(platform, sql, runAllRelativePath.getFileName().toString());
        } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException exception) {
            context.ledger().blocked(context, ArtifactType.RUN_SCRIPT, platform,
                    sourceBaseName, LEGACY_RUN_SCRIPT_PRODUCER,
                    "RUN_ALL_BLOCKED: DIALECT_RENDER_REJECTED: " + safeMessage(exception));
            return;
        }
        Files.writeString(runAllPath, sql, StandardCharsets.UTF_8);
        context.ledger().generated(context, ArtifactType.RUN_SCRIPT, platform,
                sourceBaseName, ArtifactPaths.relative(artifactRoot, runAllPath),
                "application/sql", LEGACY_RUN_SCRIPT_PRODUCER);
    }

    private static String safeSqlComment(String value) {
        return value == null ? ""
                : value.replace('\r', ' ').replace('\n', ' ')
                        .replace((char) 0x2028, ' ').replace((char) 0x2029, ' ');
    }

    private DatabaseSchema singleTableSchema(DatabaseSchema source, Table table) {
        DatabaseSchema.Builder builder = DatabaseSchema.builder(source.name().value())
                .description(source.description().value());
        // Parser recovery findings belong to the complete EA model. When producing a
        // single-table DDL, preserve only warnings explicitly scoped to that table.
        // The source schema is unchanged, so canonical JSON and run-all retain the full set.
        source.metadata().forEach((key, value) -> builder.metadata(key,
                "recovery.warnings".equalsIgnoreCase(key)
                        ? recoveryWarningsForTable(value, table) : value));
        relevantSequences(source, table).forEach(builder::addSequence);
        builder.addTable(table);
        return builder.build();
    }

    /**
     * Keeps global/unscoped recovery evidence while excluding warnings tagged for another
     * table. Unscoped findings remain global; an explicitly tagged nonmatching table is excluded.
     * Such warnings are still retained in the full-model canonical JSON and run-all.
     */
    static String recoveryWarningsForTable(String warnings, Table table) {
        if (warnings == null || warnings.isBlank()) return warnings == null ? "" : warnings;
        String tableName = table.qualifiedName().name().value();
        String qualifiedName = table.qualifiedName().toString();
        return warnings.lines()
                .filter(line -> {
                    String scopedTable = null;
                    for (String field : line.split("\\|")) {
                        if (field.regionMatches(true, 0, "table=", 0, "table=".length())) {
                            scopedTable = field.substring("table=".length()).trim();
                            break;
                        }
                    }
                    return scopedTable == null
                            || scopedTable.equalsIgnoreCase(tableName)
                            || scopedTable.equalsIgnoreCase(qualifiedName);
                })
                .collect(java.util.stream.Collectors.joining(System.lineSeparator()));
    }

    private List<Sequence> relevantSequences(DatabaseSchema schema, Table table) {
        if (schema.sequences().isEmpty()) return List.of();
        List<Sequence> result = new ArrayList<>();
        for (Sequence sequence : schema.sequences()) {
            String simpleName = sequence.qualifiedName().name().value().toUpperCase(Locale.ROOT);
            String qualifiedName = sequence.qualifiedName().toString().toUpperCase(Locale.ROOT);
            boolean used = table.columns().stream()
                    .map(column -> column.defaultValue())
                    .filter(DefaultValue::isPresent)
                    .map(defaultValue -> defaultValue.expression().toUpperCase(Locale.ROOT))
                    .anyMatch(expression -> expression.contains(qualifiedName) || expression.contains(simpleName));
            if (used) result.add(sequence);
        }
        return result;
    }

    private ValidationReport validationForTable(ValidationReport report, Table table) {
        List<ValidationIssue> issues = report.issues().stream()
                .filter(issue -> issueAppliesToTable(issue, table))
                .toList();
        return new ValidationReport(
                issues.stream().noneMatch(issue -> "ERROR".equalsIgnoreCase(issue.severity())),
                issues);
    }

    private MetadataComparisonResult metadataForTable(MetadataComparisonResult metadata, Table table) {
        String prefix = MetadataComparisonValidator.tablePath(table);
        Map<String, Long> frequencies = metadata.columnFrequencies().entrySet().stream()
                .filter(entry -> entry.getKey().equals(prefix) || entry.getKey().startsWith(prefix + "."))
                .collect(java.util.stream.Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (left, right) -> left,
                        LinkedHashMap::new));
        Map<String, String> resolvedSchemas = metadata.resolvedForeignKeySchemas().entrySet().stream()
                .filter(entry -> entry.getKey().equals(prefix) || entry.getKey().startsWith(prefix + "."))
                .collect(java.util.stream.Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (left, right) -> left,
                        LinkedHashMap::new));
        List<ValidationIssue> issues = metadata.issues().stream()
                .filter(issue -> issueAppliesToTable(issue, table))
                .toList();
        return new MetadataComparisonResult(issues, frequencies, resolvedSchemas,
                metadata.schemaExistence(), metadata.tablespaceExistence(), metadata.metadataAvailable());
    }

    private boolean issueAppliesToTable(ValidationIssue issue, Table table) {
        String path = issue.path();
        if (path == null || path.isBlank() || !path.startsWith("tables.")) return true;
        String prefix = MetadataComparisonValidator.tablePath(table);
        return path.equals(prefix) || path.startsWith(prefix + ".");
    }

    private DependencyOrder dependencyOrder(List<Table> tables) {
        Map<String, Table> byName = new LinkedHashMap<>();
        for (Table table : tables) byName.put(tableKey(table), table);

        Map<String, Integer> indegree = new LinkedHashMap<>();
        Map<String, Set<String>> dependents = new LinkedHashMap<>();
        byName.keySet().forEach(key -> {
            indegree.put(key, 0);
            dependents.put(key, new LinkedHashSet<>());
        });

        for (Table source : tables) {
            String sourceKey = tableKey(source);
            Set<String> dependencies = new LinkedHashSet<>();
            for (ForeignKey foreignKey : source.foreignKeys()) {
                String targetKey = resolveInternalTableKey(source, foreignKey, byName);
                if (targetKey != null && !targetKey.equals(sourceKey)) dependencies.add(targetKey);
            }
            indegree.put(sourceKey, dependencies.size());
            dependencies.forEach(target -> dependents.get(target).add(sourceKey));
        }

        Deque<String> queue = new ArrayDeque<>();
        indegree.forEach((key, value) -> { if (value == 0) queue.addLast(key); });
        List<Table> ordered = new ArrayList<>();
        Set<String> emitted = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            String key = queue.removeFirst();
            if (!emitted.add(key)) continue;
            ordered.add(byName.get(key));
            for (String dependent : dependents.getOrDefault(key, Set.of())) {
                int next = indegree.computeIfPresent(dependent, (ignored, value) -> value - 1);
                if (next == 0) queue.addLast(dependent);
            }
        }

        for (Table table : tables) {
            if (!emitted.contains(tableKey(table))) {
                ordered.add(table);
            }
        }

        Set<String> actualCycleKeys = actualCycleKeys(tables, byName);
        List<Table> cyclic = tables.stream()
                .filter(table -> actualCycleKeys.contains(tableKey(table)))
                .toList();
        return new DependencyOrder(List.copyOf(ordered), List.copyOf(cyclic));
    }

    private Set<String> actualCycleKeys(List<Table> tables, Map<String, Table> byName) {
        Map<String, Set<String>> graph = new LinkedHashMap<>();
        byName.keySet().forEach(key -> graph.put(key, new LinkedHashSet<>()));
        Set<String> selfLoops = new LinkedHashSet<>();

        for (Table source : tables) {
            String sourceKey = tableKey(source);
            for (ForeignKey foreignKey : source.foreignKeys()) {
                if (!foreignKey.physicalReference()) continue;
                String targetKey = resolveInternalTableKey(source, foreignKey, byName);
                if (targetKey == null) continue;
                graph.get(sourceKey).add(targetKey);
                if (targetKey.equals(sourceKey)) selfLoops.add(sourceKey);
            }
        }

        TarjanScc tarjan = new TarjanScc(graph);
        Set<String> result = new LinkedHashSet<>(selfLoops);
        for (Set<String> component : tarjan.components()) {
            if (component.size() > 1) result.addAll(component);
        }
        return result;
    }

    private String resolveInternalTableKey(
            Table source,
            ForeignKey foreignKey,
            Map<String, Table> byName) {
        String targetName = foreignKey.referencedTable().name().normalized();
        String targetSchema = foreignKey.referencedTable().schemaName()
                .map(identifier -> identifier.normalized())
                .orElseGet(() -> source.qualifiedName().schemaName()
                        .map(identifier -> identifier.normalized()).orElse(""));
        String exact = targetSchema + "." + targetName;
        if (byName.containsKey(exact)) return exact;
        return byName.entrySet().stream()
                .filter(entry -> entry.getValue().qualifiedName().name().normalized().equals(targetName))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
    }

    private String eaArtifactBaseName(DatabaseSchema schema, Table table, DatabasePlatform platform) {
        String value = tableSchema(schema, table) + "." + table.qualifiedName().name().value();
        return platform == DatabasePlatform.POSTGRESQL
                ? value.toLowerCase(Locale.ROOT)
                : value;
    }

    private String tableSchema(DatabaseSchema schema, Table table) {
        return table.qualifiedName().schemaName()
                .map(identifier -> identifier.value())
                .orElse(schema.name().value());
    }

    private String tableKey(Table table) {
        String schema = table.qualifiedName().schemaName()
                .map(identifier -> identifier.normalized()).orElse("");
        return schema + "." + table.qualifiedName().name().normalized();
    }

    private static final class TarjanScc {
        private final Map<String, Set<String>> graph;
        private final Map<String, Integer> index = new LinkedHashMap<>();
        private final Map<String, Integer> lowLink = new LinkedHashMap<>();
        private final Deque<String> stack = new ArrayDeque<>();
        private final Set<String> onStack = new LinkedHashSet<>();
        private final List<Set<String>> components = new ArrayList<>();
        private int nextIndex;

        private TarjanScc(Map<String, Set<String>> graph) {
            this.graph = graph;
        }

        private List<Set<String>> components() {
            for (String vertex : graph.keySet()) {
                if (!index.containsKey(vertex)) visit(vertex);
            }
            return List.copyOf(components);
        }

        private void visit(String vertex) {
            index.put(vertex, nextIndex);
            lowLink.put(vertex, nextIndex);
            nextIndex++;
            stack.push(vertex);
            onStack.add(vertex);

            for (String target : graph.getOrDefault(vertex, Set.of())) {
                if (!index.containsKey(target)) {
                    visit(target);
                    lowLink.put(vertex, Math.min(lowLink.get(vertex), lowLink.get(target)));
                } else if (onStack.contains(target)) {
                    lowLink.put(vertex, Math.min(lowLink.get(vertex), index.get(target)));
                }
            }

            if (Objects.equals(lowLink.get(vertex), index.get(vertex))) {
                Set<String> component = new LinkedHashSet<>();
                String current;
                do {
                    current = stack.pop();
                    onStack.remove(current);
                    component.add(current);
                } while (!current.equals(vertex));
                components.add(component);
            }
        }
    }

    private record DependencyOrder(List<Table> tables, List<Table> cyclicTables) { }
}
