package com.behsazan.schemaforge.application;

import com.behsazan.schemaforge.dialect.oracle.OracleTemporalKeyGuard;
import com.behsazan.schemaforge.domain.model.DatabaseSchema;
import com.behsazan.schemaforge.domain.model.Table;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Model-only, pre-generation Oracle compatibility evidence for known temporal PK/UK restrictions.
 * This is deliberately a narrow, versioned gate: a clean result is not certification of all Oracle SQL.
 */
public final class OracleDialectPreflight {
    public static final String CONTRACT = "schemaforge-oracle-dialect-preflight/v1";
    public static final String COVERAGE = "ORACLE_TEMPORAL_PK_UK_ONLY";

    private OracleDialectPreflight() { }

    public record Issue(String code, String table, String constraint, String column,
                        String severity, String reason) {
        public Map<String, String> manifestValue() {
            Map<String, String> result = new LinkedHashMap<>();
            result.put("code", code);
            result.put("table", table);
            result.put("constraint", constraint);
            result.put("column", column);
            result.put("severity", severity);
            result.put("reason", reason);
            return result;
        }
    }

    public record Result(int evaluatedTables, List<Issue> issues) {
        public Result {
            if (evaluatedTables < 0) throw new IllegalArgumentException("negative evaluatedTables");
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        }

        public String status() {
            return issues.isEmpty() ? "NO_DETECTED_BLOCKER_IN_SCOPE" : "BLOCKED";
        }

        public int errorCount() { return issues.size(); }

        public long blockedTableCount() {
            return issues.stream().map(Issue::table).distinct().count();
        }

        public String firstBlockReason(Table table) {
            String name = table.qualifiedName().toString();
            return issues.stream().filter(issue -> issue.table().equalsIgnoreCase(name))
                    .map(Issue::reason).findFirst().orElse(null);
        }

        public Map<String, Object> manifestValue() {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("contract", CONTRACT);
            value.put("scope", "REQUESTED_MODEL_TABLES");
            value.put("coverage", COVERAGE);
            value.put("status", status());
            value.put("evaluatedTables", evaluatedTables);
            value.put("errorCount", errorCount());
            value.put("blockedTableCount", blockedTableCount());
            value.put("issues", issues.stream().map(Issue::manifestValue).toList());
            value.put("allOracleRulesEvaluated", false);
            return value;
        }
    }

    public static Result validate(DatabaseSchema schema) {
        Objects.requireNonNull(schema, "schema");
        List<Issue> issues = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Table table : schema.tables()) {
            for (OracleTemporalKeyGuard.Violation item : OracleTemporalKeyGuard.violations(table)) {
                String fingerprint = item.table() + "/" + item.constraint() + "/" + item.column();
                if (!seen.add(fingerprint)) continue;
                issues.add(new Issue(item.code(), item.table(), item.constraint(), item.column(),
                        "ERROR", item.message()));
            }
        }
        return new Result(schema.tables().size(), issues);
    }
}
