package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.artifact.ArtifactGenerationContext;
import com.behsazan.schemaforge.artifact.ArtifactNamingPolicy;
import com.behsazan.schemaforge.artifact.ArtifactPaths;
import com.behsazan.schemaforge.artifact.ArtifactType;
import com.behsazan.schemaforge.dialect.Dialect;
import com.behsazan.schemaforge.dialect.NumericMappingStrategy;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.generation.DdlGenerator;
import com.behsazan.schemaforge.glossary.GlossaryDdlHints;
import com.behsazan.schemaforge.glossary.GlossaryReportWriter;
import com.behsazan.schemaforge.metadata.repository.FailureIsolatingMetadataRepository;
import com.behsazan.schemaforge.metadata.repository.MetadataRepository;
import com.behsazan.schemaforge.metadata.repository.MetadataRepositoryResolver;
import com.behsazan.schemaforge.metadata.validation.MetadataComparisonResult;
import com.behsazan.schemaforge.metadata.validation.MetadataComparisonValidator;
import com.behsazan.schemaforge.specification.json.JsonExporter;
import com.behsazan.schemaforge.specification.parser.SpecificationSource;
import com.behsazan.schemaforge.specification.parser.WordSpecificationParser;
import com.behsazan.schemaforge.specification.parser.legacy.LegacyWordSpecificationParser;
import com.behsazan.schemaforge.specification.validation.ValidationIssue;
import com.behsazan.schemaforge.specification.validation.ValidationReport;
import com.behsazan.schemaforge.validation.mariadb.MariaDbDdlSanityChecker;
import com.behsazan.schemaforge.validation.oracle.OracleDdlSanityChecker;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Orchestrates the shared Standard Word and Legacy Word generation pipeline.
 *
 * <p>The parser/recovery implementations, preparation pipeline, DBMS generators,
 * metadata comparison behavior, producer implementations, artifact naming and
 * Ledger semantics are unchanged. This class only moves the existing document
 * orchestration boundary out of the REST-facing facade.</p>
 */
public final class DocumentGenerationOrchestrator {
    private final SchemaPreparationService preparationService;
    private final MetadataRepositoryResolver metadataRepositoryResolver;
    private final ArtifactNamingPolicy artifactNamingPolicy;
    private final DiagramArtifactProducer diagramArtifactProducer;
    private final MigrationArtifactProducer migrationArtifactProducer;
    private final ComparisonArtifactProducer comparisonArtifactProducer;
    private final CrudArtifactProducer crudArtifactProducer;
    private final LegacyWordSpecificationParser legacyWordSpecificationParser;
    private final OracleDdlSanityChecker oracleDdlSanityChecker;
    private final MariaDbDdlSanityChecker mariaDbDdlSanityChecker = new MariaDbDdlSanityChecker();
    private final NumericMappingStrategy numericMappingStrategy;
    private final GlossaryReportWriter glossaryReportWriter;

    public DocumentGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            ArtifactNamingPolicy artifactNamingPolicy,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            OracleDdlSanityChecker oracleDdlSanityChecker) {
        this(
                preparationService, metadataRepositoryResolver, artifactNamingPolicy,
                diagramArtifactProducer, migrationArtifactProducer, comparisonArtifactProducer,
                crudArtifactProducer, oracleDdlSanityChecker, DialectFactory.configuredNumericMappingStrategy());
    }

    public DocumentGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            ArtifactNamingPolicy artifactNamingPolicy,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            OracleDdlSanityChecker oracleDdlSanityChecker,
            NumericMappingStrategy numericMappingStrategy) {
        this(preparationService, metadataRepositoryResolver, artifactNamingPolicy,
                diagramArtifactProducer, migrationArtifactProducer, comparisonArtifactProducer,
                crudArtifactProducer, oracleDdlSanityChecker, numericMappingStrategy, null);
    }

    public DocumentGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            ArtifactNamingPolicy artifactNamingPolicy,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            OracleDdlSanityChecker oracleDdlSanityChecker,
            NumericMappingStrategy numericMappingStrategy,
            GlossaryReportWriter glossaryReportWriter) {
        this(preparationService, metadataRepositoryResolver, artifactNamingPolicy,
                diagramArtifactProducer, migrationArtifactProducer, comparisonArtifactProducer,
                crudArtifactProducer, new LegacyWordSpecificationParser(), oracleDdlSanityChecker,
                numericMappingStrategy, glossaryReportWriter);
    }

    DocumentGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            ArtifactNamingPolicy artifactNamingPolicy,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            LegacyWordSpecificationParser legacyWordSpecificationParser,
            OracleDdlSanityChecker oracleDdlSanityChecker) {
        this(
                preparationService, metadataRepositoryResolver, artifactNamingPolicy,
                diagramArtifactProducer, migrationArtifactProducer, comparisonArtifactProducer,
                crudArtifactProducer, legacyWordSpecificationParser, oracleDdlSanityChecker,
                DialectFactory.configuredNumericMappingStrategy());
    }

    DocumentGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            ArtifactNamingPolicy artifactNamingPolicy,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            LegacyWordSpecificationParser legacyWordSpecificationParser,
            OracleDdlSanityChecker oracleDdlSanityChecker,
            NumericMappingStrategy numericMappingStrategy) {
        this(preparationService, metadataRepositoryResolver, artifactNamingPolicy,
                diagramArtifactProducer, migrationArtifactProducer, comparisonArtifactProducer,
                crudArtifactProducer, legacyWordSpecificationParser, oracleDdlSanityChecker,
                numericMappingStrategy, null);
    }

    private DocumentGenerationOrchestrator(
            SchemaPreparationService preparationService,
            MetadataRepositoryResolver metadataRepositoryResolver,
            ArtifactNamingPolicy artifactNamingPolicy,
            DiagramArtifactProducer diagramArtifactProducer,
            MigrationArtifactProducer migrationArtifactProducer,
            ComparisonArtifactProducer comparisonArtifactProducer,
            CrudArtifactProducer crudArtifactProducer,
            LegacyWordSpecificationParser legacyWordSpecificationParser,
            OracleDdlSanityChecker oracleDdlSanityChecker,
            NumericMappingStrategy numericMappingStrategy,
            GlossaryReportWriter glossaryReportWriter) {
        this.glossaryReportWriter = glossaryReportWriter;
        this.preparationService = Objects.requireNonNull(preparationService, "preparationService must not be null");
        this.metadataRepositoryResolver = Objects.requireNonNull(
                metadataRepositoryResolver, "metadataRepositoryResolver must not be null");
        this.artifactNamingPolicy = Objects.requireNonNull(artifactNamingPolicy, "artifactNamingPolicy must not be null");
        this.diagramArtifactProducer = Objects.requireNonNull(
                diagramArtifactProducer, "diagramArtifactProducer must not be null");
        this.migrationArtifactProducer = Objects.requireNonNull(
                migrationArtifactProducer, "migrationArtifactProducer must not be null");
        this.comparisonArtifactProducer = Objects.requireNonNull(
                comparisonArtifactProducer, "comparisonArtifactProducer must not be null");
        this.crudArtifactProducer = Objects.requireNonNull(crudArtifactProducer, "crudArtifactProducer must not be null");
        this.legacyWordSpecificationParser = Objects.requireNonNull(
                legacyWordSpecificationParser, "legacyWordSpecificationParser must not be null");
        this.oracleDdlSanityChecker = Objects.requireNonNull(
                oracleDdlSanityChecker, "oracleDdlSanityChecker must not be null");
        this.numericMappingStrategy = Objects.requireNonNull(
                numericMappingStrategy, "numericMappingStrategy must not be null");
    }

    /** Parses, prepares and generates all artifacts for one Standard Word specification. */
    public PreparedSchema generateStandardWord(
            Path input, Path output, ArtifactGenerationContext context) throws IOException {
        return generateStandardWord(input, output, context, null);
    }

    /** Parses, prepares and generates all artifacts using request-level audit options. */
    public PreparedSchema generateStandardWord(
            Path input,
            Path output,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions) throws IOException {
        return generateStandardWord(
                input, output, context, auditOptions, Set.of(DatabasePlatform.values()), TimestampSemantics.SOURCE);
    }

    public PreparedSchema generateStandardWord(
            Path input,
            Path output,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions,
            Set<DatabasePlatform> platforms) throws IOException {
        return generateStandardWord(input, output, context, auditOptions, platforms, TimestampSemantics.SOURCE);
    }

    public PreparedSchema generateStandardWord(
            Path input,
            Path output,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions,
            Set<DatabasePlatform> platforms,
            TimestampSemantics timestampSemantics) throws IOException {
        Objects.requireNonNull(platforms, "platforms must not be null");
        Objects.requireNonNull(timestampSemantics, "timestampSemantics must not be null");
        if (platforms.isEmpty()) {
            throw new IllegalArgumentException("At least one database platform must be selected");
        }
        DatabaseSchema parsed;
        try (InputStream stream = Files.newInputStream(input)) {
            parsed = new WordSpecificationParser().parse(
                    new SpecificationSource(input.getFileName().toString(), stream));
        }
        PreparedSchema prepared = auditOptions == null
                ? preparationService.prepare(parsed, timestampSemantics)
                : preparationService.prepare(parsed, auditOptions, timestampSemantics);
        ValidationReport combinedReport = writeDatabaseOutputs(
                prepared, output, stripExtension(input.getFileName().toString()), context, platforms);
        return new PreparedSchema(prepared.schema(), combinedReport);
    }

    /** Parses, prepares and generates all artifacts for one Legacy Word specification. */
    public PreparedSchema generateLegacyWord(
            Path input,
            Path output,
            String schemaName,
            ArtifactGenerationContext context) throws IOException {
        return generateLegacyWord(input, output, schemaName, context, null);
    }

    /** Parses, prepares and generates Legacy Word artifacts using request-level audit options. */
    public PreparedSchema generateLegacyWord(
            Path input,
            Path output,
            String schemaName,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions) throws IOException {
        return generateLegacyWord(
                input, output, schemaName, context, auditOptions,
                Set.of(DatabasePlatform.values()), TimestampSemantics.SOURCE);
    }

    public PreparedSchema generateLegacyWord(
            Path input,
            Path output,
            String schemaName,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions,
            Set<DatabasePlatform> platforms) throws IOException {
        return generateLegacyWord(
                input, output, schemaName, context, auditOptions, platforms, TimestampSemantics.SOURCE);
    }

    public PreparedSchema generateLegacyWord(
            Path input,
            Path output,
            String schemaName,
            ArtifactGenerationContext context,
            AuditGenerationOptions auditOptions,
            Set<DatabasePlatform> platforms,
            TimestampSemantics timestampSemantics) throws IOException {
        Objects.requireNonNull(platforms, "platforms must not be null");
        Objects.requireNonNull(timestampSemantics, "timestampSemantics must not be null");
        if (platforms.isEmpty()) {
            throw new IllegalArgumentException("At least one database platform must be selected");
        }
        DatabaseSchema parsed = legacyWordSpecificationParser.parse(
                input.getParent(), input, schemaName);
        PreparedSchema prepared = auditOptions == null
                ? preparationService.prepare(parsed, timestampSemantics)
                : preparationService.prepare(parsed, auditOptions, timestampSemantics);
        ValidationReport combinedReport = writeDatabaseOutputs(
                prepared, output, stripExtension(input.getFileName().toString()), context, platforms);
        return new PreparedSchema(prepared.schema(), combinedReport);
    }

    private ValidationReport writeDatabaseOutputs(
            PreparedSchema prepared,
            Path output,
            String baseName,
            ArtifactGenerationContext context,
            Set<DatabasePlatform> platforms) throws IOException {
        DatabaseSchema schema = prepared.schema();
        ValidationReport report = prepared.validationReport();
        List<ValidationIssue> jsonIssues = new ArrayList<>(report.issues());
        GlossaryDdlHints ddlHints = glossaryReportWriter == null ? null : glossaryReportWriter.ddlHints();

        // All normal artifacts in one top-level request share the same timestamp.
        String timestamp = context.generationTimestamp();

        // Metadata is queried once per database output. The same request-scoped repository
        // is reused by migration, comparison and CRUD so live-table/schema caches survive phases.
        Map<DatabasePlatform, MetadataRepository> requestRepositories = new EnumMap<>(DatabasePlatform.class);
        Set<DatabasePlatform> crudSafePlatforms = EnumSet.copyOf(platforms);
        InputSqlSafetyValidator safetyValidator = new InputSqlSafetyValidator();
        DbaReviewSqlWriter reviewWriter = new DbaReviewSqlWriter();
        for (DatabasePlatform platform : DatabasePlatform.values()) {
            if (!platforms.contains(platform)) continue;
            Dialect dialect = DialectFactory.create(platform, numericMappingStrategy);
            MetadataRepository repository = FailureIsolatingMetadataRepository.wrap(
                    platform, metadataRepositoryResolver.resolve(platform));
            requestRepositories.put(platform, repository);
            MetadataComparisonResult metadata = new MetadataComparisonValidator(
                    dialect, repository, false).validate(schema);
            comparisonArtifactProducer.preloadLiveTables(schema, repository, metadata);
            metadata.issues().stream()
                    .map(issue -> new ValidationIssue(
                            issue.severity(), issue.code(),
                            "dialects." + platform.commandLineName() + "." + issue.path(),
                            "[" + platform.name() + "] " + issue.message()))
                    .forEach(jsonIssues::add);

            List<ValidationIssue> safetyIssues = safetyValidator.validate(platform, dialect, schema);
            jsonIssues.addAll(safetyIssues);
            ValidationReport platformReport = InputSqlSafetyValidator.merge(report, safetyIssues);
            List<ValidationIssue> blockers = platformReport.issues().stream()
                    .filter(issue -> "ERROR".equalsIgnoreCase(issue.severity())).toList();
            if (!blockers.isEmpty()) {
                // Word outputs are one DDL script per platform, not one per table.
                // Therefore the entire script is blocked when any table has an ERROR.
                crudSafePlatforms.remove(platform);
                context.ledger().blocked(context, ArtifactType.DDL, platform,
                        baseName, "DdlGenerator", "INPUT_VALIDATION_BLOCKED: "
                                + blockers.getFirst().code() + ": " + blockers.getFirst().message());
                reviewWriter.write(output, context, platform, baseName, blockers);
            } else {
                try {
                    String sql = new DdlGenerator(dialect).withGlossaryHints(ddlHints)
                            .generate(schema, platformReport, metadata);
                    Path ddlRelativePath = artifactNamingPolicy.ddlRelativePath(baseName, platform, timestamp);
                    requireValidDdl(platform, sql, ddlRelativePath.getFileName().toString());
                    Path ddlPath = output.resolve(ddlRelativePath);
                    Files.createDirectories(ddlPath.getParent());
                    Files.writeString(ddlPath, sql, StandardCharsets.UTF_8);
                    context.ledger().generated(context, ArtifactType.DDL, platform,
                            baseName, ArtifactPaths.relative(output, ddlPath),
                            "application/sql", "DdlGenerator");
                } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException exception) {
                    crudSafePlatforms.remove(platform);
                    String message = exception.getMessage() == null ? exception.getClass().getSimpleName()
                            : exception.getMessage().replace('\r', ' ').replace('\n', ' ');
                    List<ValidationIssue> renderIssues = new ArrayList<>();
                    for (com.behsazan.schemaforge.domain.model.Table table : schema.tables()) {
                        renderIssues.add(new ValidationIssue("ERROR", "DDL_RENDER_REJECTED",
                                "tables." + table.qualifiedName().name().value(),
                                "Target " + platform.commandLineName() + " rejected SQL generation: " + message));
                    }
                    if (renderIssues.isEmpty()) {
                        renderIssues.add(new ValidationIssue("ERROR", "DDL_RENDER_REJECTED", "schema",
                                "Target " + platform.commandLineName() + " rejected SQL generation: " + message));
                    }
                    jsonIssues.addAll(renderIssues);
                    platformReport = InputSqlSafetyValidator.merge(platformReport, renderIssues);
                    context.ledger().blocked(context, ArtifactType.DDL, platform, baseName,
                            "DdlGenerator", "DDL_RENDER_REJECTED: " + message);
                    reviewWriter.write(output, context, platform, baseName, renderIssues);
                }
            }

            // The validation report must reach migration too. A blocked CREATE must not
            // leak a known-bad table as executable Flyway ALTER SQL.
            migrationArtifactProducer.writeMigrationArtifacts(
                    schema, repository, output, platform, context, platformReport);
            comparisonArtifactProducer.writeComparisonWorkbooks(
                    schema, repository, metadata, output, timestamp, platform, dialect, context);
        }

        crudArtifactProducer.writeMetadataCrudArtifacts(
                schema, output, baseName, timestamp, context, crudSafePlatforms, requestRepositories);
        diagramArtifactProducer.writeMermaidArtifact(schema, output, baseName, timestamp, context);
        diagramArtifactProducer.writeGraphvizArtifact(schema, output, baseName, timestamp, context);
        diagramArtifactProducer.writeConceptualErdArtifacts(schema, output, baseName, timestamp, context);

        ValidationReport jsonReport = new ValidationReport(
                jsonIssues.stream().noneMatch(issue -> "ERROR".equalsIgnoreCase(issue.severity())),
                jsonIssues);
        Path jsonPath = output.resolve(artifactNamingPolicy.canonicalJsonRelativePath(baseName, timestamp));
        Files.createDirectories(jsonPath.getParent());
        new JsonExporter().write(jsonPath, schema, jsonReport);
        context.ledger().generated(context, ArtifactType.CANONICAL_JSON, null,
                baseName, ArtifactPaths.relative(output, jsonPath),
                "application/json", "JsonExporter");
        return jsonReport;
    }

    private void requireValidDdl(DatabasePlatform platform, String sql, String source) {
        if (platform == DatabasePlatform.ORACLE) {
            oracleDdlSanityChecker.requireValid(sql, source);
        } else if (platform == DatabasePlatform.MARIADB) {
            mariaDbDdlSanityChecker.requireValid(sql, source);
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
