# SchemaForge V4 — EA FK Name Collision Deterministic Recovery (R1)

**Date:** 2026-11-14  
**Change:** `EA_FK_ASSOCIATION_CONFLICT` source-operation name collision recovery  
**Baseline:** `schema-forge-v4-2026-11-14-0949.zip` with the previously accepted R3 validation-scope fix already installed on the user's Windows project.  
**Scope:** EA XMI parser + structured recovery issue; no DBMS-specific DDL generator change.

## Root cause

Native EA XMI 1.1 can export distinct FK operations with the same truncated operation name and even the same EA GUID. The previous index used only `sourceTableId + sourceOperationName` and selected `.findFirst()` among duplicate operations. Because more than one Association shared the same name, SchemaForge reported `EA_FK_ASSOCIATION_CONFLICT` and omitted those physical FKs.

## Change

1. Require the source columns expressed by the Association mapping to match the FK operation's input parameters, in column order. When source columns are absent, name-only matching is allowed **only for a single matching operation**.
2. Use `(source table identity, original operation name, ordered FK source-column list)` as the association binding identity, distinguishing different physical FKs with the same truncated EA operation name.
3. Retain existing fail-closed behavior when multiple Associations map to the same fully identified operation or multiple operations are structurally indistinguishable.
4. Emit a structured `WARNING` named `EA_FK_SOURCE_NAME_COLLISION_RECOVERED` for each deterministically recovered FK. This warning is preserved by `SqlIssueCatalog`, the per-table issue scoping from R3, and model-wide reporting.
5. Keep `SpecificationNormalizer` and `LogicalObjectNamingPolicy` unchanged: their existing structure-based names are unique for the 40 recovered Customer FKs.

## Evidence — actual compilation and model parsing

Main modified Java classes: successfully compiled with JDK 21 using project sourcepaths. A local Java smoke harness (not Maven/JUnit) parsed the original supplied Customer file and other EA files.

| Model | Before | After | Result |
|---|---:|---:|---|
| Customer v0.6, tables | 356 | 356 | unchanged |
| Customer v0.6, physical FKs | 500 | **540** | +40 |
| Customer v0.6, parser FK association conflicts | 18 | **0** | resolved |
| Customer v0.6, recovery warnings | 0 name-collision recovered | **40** | traced |
| Customer v0.6, old FK semantic signatures | 500 | **500 unchanged** | no lost/changed FK |
| Collateral candidate, physical FKs | 41 | **41** | no regression |
| IAM TARGET R0.9, physical FKs | — | **54** | parser smoke |
| FCE candidate, physical FKs | — | **14** | parser smoke |

The 40 newly recovered FKs were checked against the 356-table model: **0 missing target tables, 0 missing referenced columns, 0 references to non-PK/non-UK columns**. All 500 previously generated FK semantic signatures remain exactly unchanged. One datatype difference remains (`LEGAL_ENTITY_INCORPORATION_REQUESTS.PARTY_ID` to `ORGANIZATIONS.ORGANIZATION_ID`), which was already present before this patch.

Two new fixture scenarios plus the optional full Customer regression and the two existing association recovery tests passed with a local Java assertion harness using lightweight test API substitutes. **This does not constitute a completed Maven/JUnit acceptance run**; the Windows acceptance script below is mandatory.

## Files included

- `src/main/java/com/behsazan/schemaforge/specification/parser/ea/EnterpriseArchitectXmlParser.java`
- `src/main/java/com/behsazan/schemaforge/generation/issue/SqlIssueCatalog.java`
- `src/test/java/com/behsazan/schemaforge/specification/parser/ea/EaFkNameCollisionDeterministicRecoveryTest.java`
- `scripts/accept-ea-fk-collision-20261114.cmd`
- `scripts/verify-ea-fk-collision-20261114.py`
- `docs/releases/EA_FK_Name_Collision_40_Recovered_20261114.csv`
- review diffs, release note and `INSTALL.txt`

## Installation and acceptance

Back up any local edits in both existing Java classes, then extract the full ZIP in the project root. This patch intentionally **does not replace R3's `EaGenerationOrchestrator.java`**.

From a Windows CMD:

```cmd
cd /d E:\Git\schema-forge
call scripts\accept-ea-fk-collision-20261114.cmd "E:\path\to\Bank_Mellat_Customer_EA_XMI_1_1_Matched_v0_6.xml"
```

The full input path is optional; without it, the model-specific test is skipped. When provided, the new JUnit test must verify `356 tables / 540 FKs / 40 recovery warnings / 0 EA_FK_ASSOCIATION_CONFLICT`.

Then stop/restart the Backend, regenerate the **combined** Customer XMI using all seven DBMS, and run:

```cmd
py -3 scripts\verify-ea-fk-collision-20261114.py "E:\path\to\new-output.zip"
```

The ZIP verifier expects 540 canonical FKs, 40 model recovery warnings, zero old conflicts, 356 table DDL files and one run-all for each of six DBMS, and the **pre-existing** one missing SQL Server table + run-all (2 blocked artifacts). These figures belong to the specific combined Customer v0.6 cohort, not arbitrary EA models.

## Deliberate exclusions and remaining problems

- **Only original combined XMI is covered.** Independent `Reference` and `Operational` XMLs omit 322 cross-group Associations; this patch does **not** implement Multi-Input EA Model Federation. The previous 299 lost cross-group FK relationships will remain lost if these are generated separately.
- **Not fixed:** 33 Associations without a matching FK operation, 5 legacy destination-column overrides, 4 duplicated UK constraints, the SQL Server type mismatch, and approval/governance of logical-to-physical FK promotion.
- Do not disable SQL Server validation or promote `PARTIAL_SUCCESS` to `SUCCESS` automatically.
- The tests above are static/parser tests, not deployment executions on seven real DBMS instances.
