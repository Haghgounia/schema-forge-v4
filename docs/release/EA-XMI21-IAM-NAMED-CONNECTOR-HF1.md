# SchemaForge V4 — EA XMI 2.1 / IAM Named FK Connector HF1

Status: **DELIVERED; local acceptance pending**. Based on `schema-forge-v4-2026-11-17-1617.zip`, with accepted UI-R1/R2/R3 overlays. Backend REST contracts and DB schema are unchanged. This patch does not access a live DBMS or execute DDL.

## Root cause and reproduction

The user's `IAM_Target_Data_Model_EA_XMI_2_1_v1_1_DESIGN_ONLY.xml` passes the EA inventory endpoint: 19 UML physical tables, 160 properties and 36 associations. Generation then fails before rendering SQL with HTTP 400:

`EA XMI 2.1 connector mapping missing: FK_IDENTITY_LINKS_PRINCIPAL_1`

The EA XMI 2.1 extension contains explicit `FKColumns`, `PKColumns`, `FKOperation` and `ReferencedKeyOperation` tags. When an association name exactly matches an FK operation, the parser mistakenly chooses a different, portable connector dialect requiring `A.COLUMN -> B.COLUMN` inside documentation. The supplied file instead uses legitimate EA prose `A(COLUMN) references B(COLUMN)` with authoritative tagged column mappings.

`umlConstraintCount=0` in the inspection response counts only UML `ownedRule` elements; PK/UK/FK/CHECK constraints in this EA export are stored as `ownedOperation` plus EA extension metadata. **It does not mean that this design contains no physical constraints.**

## Changes

1. Always validate and use complete explicit `FKColumns`/`PKColumns` mappings when present, including connectors whose full names match the source FK operation. Incomplete tags and contradictory portable `->` mapping are rejected (fail closed).
2. Recognize a restricted **explicit Oracle `REGEXP_LIKE(column, 'pattern'[, 'flags'])`** CHECK definition without inferring SQL from natural-language prose. The imported CHECK is retained verbatim for Oracle; no automatic cross-DBMS translation is claimed.
3. On EA generation only, expose a bounded, recognized parser error from `schemaforge-rest-error/v1` in the UI; arbitrary REST/Java messages remain hidden.
4. Rename the UI inventory label from misleading `Rules` to `UML ownedRule`, with explanatory text.
5. Add Java regression cases for named tagged FK and incomplete tags, and UI tests for safe error handling and inventory semantics.

## Parser + Oracle DDL offline smoke verification

The attached XMI was parsed locally with Java 21. The patched parser recovered:

| Object | Count |
|---|---:|
| Physical EA tables | 19 |
| Columns | 160 |
| PK | 19 |
| UK | 32 |
| FK | 36 |
| CHECK | 27 |
| Unresolved CHECK warnings | 0 |

Oracle DDL generated from the canonical schema contained 19 `CREATE TABLE`, 36 `FOREIGN KEY`, and 27 `CHECK(` statements, including the explicit `REGEXP_LIKE(PRINCIPAL_UUID, ...)`. The original 19-table/157-column/35-FK regression fixture still parsed successfully. Three new Java regression cases ran successfully against a locally generated minimal harness. Three added UI tests passed, along with the existing EA preflight and REST contract tests (9/9 focused Node tests).

This is **not** proof that the output has been deployed or accepted in an Oracle database. The XML identifies itself as design-only. SQL should receive DBA/design review before any execution; Oracle-specific CHECK syntax must not be assumed portable across other DBMS platforms.

## Installation

Extract the delta ZIP into the root of the project `E:\Git\schema-forge` **on top of the already accepted UI-R3 code**. Only the six explicitly listed files in the ZIP are replaced/added; no README is placed in the repository root.

## Windows CMD acceptance

```cmd
cd /d E:\Git\schema-forge
mvnw.cmd -Dtest=EnterpriseArchitectIamTaggedFkRegressionTest,EnterpriseArchitectIamCheckProseRegressionTest,EnterpriseArchitectIamNamedConnectorRegressionTest test
cd /d E:\Git\schema-forge\ui
npm run typecheck
npm run test
npm run build
```

Then start the normal SchemaForge backend and UI, choose **EA Physical XML / XMI**, upload the same IAM 2.1 v1.1 file, select **Oracle**, keep `primaryKeyAsIdentity` **off** unless explicitly required, and choose schema `IAM` if needed. Re-run generation and inspect the ZIP/SQL and manifest. The backend must be rebuilt/restarted for the Java source fix to take effect; the Vite build alone is insufficient.

## Acceptance / rollback gates

- Parser counts exactly **19 / 160 / 19 PK / 32 UK / 36 FK / 27 CHECK**, with no unresolved-check or FK association warnings for this model.
- The selected Oracle DDL contains 19 tables, 36 FKs and 27 CHECKs, including the UUID REGEXP_LIKE constraint.
- Previous FK-tag and check-prose regression tests remain green. No inferred FK or natural-language CHECK conversion is introduced.
- UI handles HTTP 400 with recognized parser diagnostics only, no untrusted exception disclosure.
- Targeted Maven tests and full UI typecheck/tests/build pass on the user's Windows environment.

Rollback consists of restoring the overwritten source files from the preceding Git revision; no migrations, DB data, or persistent UI preferences are changed.
