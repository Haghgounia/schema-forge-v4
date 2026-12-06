# IAM Check Prose recovery candidate

Base: 2026-11-17 IAM Tagged FK Recovery candidate (not the unpatched November 17 baseline).

Changes:
- Strictly translate two XMI `iff` forms and one explicit both-null-or-populated form into row-local SQL CHECK predicates.
- Require declared referenced columns; require a non-null left operand for literal equality iff null.
- Keep three other non-row-local or underspecified natural-language business rules unresolved; never synthesize triggers or table-wide assertions.
- Preserve existing 35-FK recovery logic unchanged.
- Add `EnterpriseArchitectIamCheckProseRegressionTest` to verify 35 FK, two iff translations, one null-pair rule, and three remaining unresolved checks.

Acceptance command on Windows CMD after copying files over existing IAM FK candidate:

cd /d E:\Git\schema-forge
mvnw.cmd clean -Dtest=EnterpriseArchitectIamCheckProseRegressionTest,EnterpriseArchitectIamTaggedFkRegressionTest,EaConstraintConsistencyRegressionTest,EaFkNameCollisionDeterministicRecoveryTest test

Java/Maven full acceptance NOT executed in the packaging environment; run the command above before acceptance.
