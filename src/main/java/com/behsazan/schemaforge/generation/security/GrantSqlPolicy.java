package com.behsazan.schemaforge.generation.security;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Restrictive, executable-safe subset for table GRANTS source options.
 * Unknown principal syntaxes and privileges require DBA review; never concatenate them into SQL.
 */
public final class GrantSqlPolicy {
    private static final Pattern GRANT = Pattern.compile(
            "(?i)^\\s*([A-Z]+(?:\\s*,\\s*[A-Z]+)*)\\s+TO\\s+([A-Z_][A-Z0-9_$#]*)\\s*$");
    private static final Set<String> PRIVILEGES = Set.of(
            "SELECT", "INSERT", "UPDATE", "DELETE", "REFERENCES");

    private GrantSqlPolicy() { }

    public static List<Grant> parse(String option) {
        if (option == null || option.isBlank()) return List.of();
        List<Grant> result = new ArrayList<>();
        for (String instruction : option.split("[;\\r\\n]+", -1)) {
            if (instruction.isBlank()) continue;
            Matcher match = GRANT.matcher(instruction);
            if (!match.matches()) {
                throw new IllegalArgumentException(
                        "GRANTS_OPTION_UNSAFE: Only a comma-separated table privilege allowlist "
                                + "followed by TO and a simple principal identifier is supported");
            }
            LinkedHashSet<String> privileges = new LinkedHashSet<>();
            for (String privilege : match.group(1).split(",")) {
                String normalized = privilege.trim().toUpperCase(Locale.ROOT);
                if (!PRIVILEGES.contains(normalized) || !privileges.add(normalized)) {
                    throw new IllegalArgumentException(
                            "GRANTS_OPTION_UNSAFE: Unsupported or repeated table privilege");
                }
            }
            result.add(new Grant(String.join(", ", privileges), match.group(2)));
        }
        return List.copyOf(result);
    }

    public record Grant(String privileges, String principal) { }
}
