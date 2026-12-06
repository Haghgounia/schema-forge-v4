# SchemaForge V4 — EA Constraint Consistency R1

Date: 2026-11-14  
Status: **Java 21 compilation and offline regression PASS; Maven, generated seven-DBMS ZIP, and live DBMS acceptance pending**.

## Background

The fixed Customer EA XMI has 356 tables, 2,418 columns, 573 FK associations and 259 declared UNIQUE operations. The current Canonical model physically repeated four UNIQUE constraints and selected five wrong FK destination columns whenever `FKINFO.DST=PK_*` contradicted the explicit EA `Association` column map.

The five source-model conflicts are:

| Source table | Source column | EA `DST` key | Declared PK column | Explicit association target | Valid alternate key |
|---|---|---|---|---|---|
| `PERSON_EDUCATION_RECORDS` | `PARTY_ID` | `PK_PERSONS` | `PERSON_ID` | `PERSONS.PARTY_ID` | `UQ_PERSONS_PARTY_ID` |
| `PERSON_BIRTH_PLACES` | `PARTY_ID` | `PK_PERSONS` | `PERSON_ID` | `PERSONS.PARTY_ID` | `UQ_PERSONS_PARTY_ID` |
| `PERSON_LIFE_STATUSES` | `PARTY_ID` | `PK_PERSONS` | `PERSON_ID` | `PERSONS.PARTY_ID` | `UQ_PERSONS_PARTY_ID` |
| `PERSON_LEGAL_CAPACITY_DECISIONS` | `PARTY_ID` | `PK_PERSONS` | `PERSON_ID` | `PERSONS.PARTY_ID` | `UQ_PERSONS_PARTY_ID` |
| `LEGAL_ENTITY_INCORPORATION_REQUESTS` | `PARTY_ID` | `PK_ORGANIZATIONS` | `ORGANIZATION_ID` | `ORGANIZATIONS.PARTY_ID` | `UQ_ORGANIZATIONS_PARTY_ID` |

The SQL Server `DECIMAL(9,0)` vs `DECIMAL(8,0)` failure resulted from selecting `ORGANIZATION_ID` instead of `PARTY_ID`; the latter uses the compatible numeric source type. The other four defects were hidden on some DBMS because both source and wrongly selected target were numeric.

## Change set

1. `EnterpriseArchitectXmlParser.buildTable`: deduplicate same ordered-column UNIQUE operations **only when** deferral properties match. Warn with `EA_DUPLICATE_UNIQUE_KEY_COLLAPSED`. If enforcement flags conflict, throw `EA_UNIQUE_KEY_DEFINITION_CONFLICT` rather than silently drop or rename a constraint.
2. `EnterpriseArchitectXmlParser.addForeignKey`: compare the explicit `Association` column-pair mapping with the declared target operation. On disagreement, prefer explicit columns **only if** its complete source-column mapping matches the local FK and a target PK/UK with those exact referenced columns exists; emit `EA_FK_TARGET_KEY_MAPPING_RECOVERED`. Otherwise emit `EA_FK_TARGET_KEY_MAPPING_CONFLICT` and omit only that unsafe FK.
3. `EnterpriseArchitectXmlParser`: report repeated FK `ea_guid` once per `(table, GUID)` with `EA_FK_OPERATION_GUID_REUSED`; do not mutate source GUIDs.
4. `SqlIssueCatalog`: give recovered/deduplicated/GUID findings `WARNING`, and unresolved target mapping `ERROR`, on table-specific paths.

The patch does **not** touch the previously accepted R3 `EaGenerationOrchestrator` per-table warning-scoping fix and does not change FK collision binding R1.

## Offline acceptance evidence

| Check | Baseline | Patched | Status |
|---|---:|---:|---|
| Fixed Customer tables | 356 | 356 | PASS |
| Fixed Customer columns | 2,418 | 2,418 | PASS |
| Fixed Customer physical FKs | 573 | 573 | PASS |
| Fixed Customer physical UNIQUE constraints | 259 | **255** | PASS |
| Duplicate UNIQUE constraints by physical name/columns | 4 groups | 0 | PASS |
| Associations referencing the wrong named target key | 5 | **5 safely recovered to explicit UK** | PASS |
| FK datatype mismatches across the 573 corrected references | 1 known | **0 in Canonical** | PASS |
| Unresolved target mapping conflicts | — | 0 | PASS |
| Reused GUID groups across FK operations | 18 | 18 **reported, not changed** | PASS (diagnostic) |
| Collateral tables / FKs / UNIQUE | 26 / 41 / 46 | **unchanged** | PASS |
| Original Matched Customer FK coverage | 540 | 540 | PASS |
| Java 21 source compilation | — | 2 changed production files compiled | PASS |
| Direct Java regression assertions | — | 10 passed | PASS |

The four duplicate UNIQUE groups were `PERSONS.PARTY_ID`, `ORGANIZATIONS.PARTY_ID`, `BIRTH_CERTIFICATE_DETAILS.PARTY_IDENTITY_DOCUMENT_ID` and `NATIONAL_IDENTITY_CARD_DETAILS.PARTY_IDENTITY_DOCUMENT_ID`.

A direct before/after comparison of all 573 FK signatures shows **exactly five referenced-column changes and no other FK changes**. The four former UNIQUE collision names lose their deterministic collision suffix once the redundant second key is removed (e.g. `UK_PERSONS_PARTY_ID_29EA5A52` becomes `UK_PERSONS_PARTY_ID`). This intentional naming difference should be reviewed if comparing against historical DDL or migration manifests.

## Windows Maven acceptance

```cmd
cd /d E:\Git\schema-forge
call scripts\accept-ea-constraint-consistency-20261114.cmd "D:\Sample-Docs\Enterprise Archicture\Bank_Mellat_Customer_All_EA_FK_Fixed_v0_6.xml"
```

The script selects the new test and the previous targeted FK/DDL tests, deliberately not running unrelated fixture-dependent tests (`docs/samples` and `distribution/scripts` were absent in the user's local source tree). Do not interpret this as acceptance of the full 1,084-test suite.

Rebuild and **restart** the backend, regenerate the fixed XMI using all seven dialects, then:

```cmd
py -3 scripts\verify-ea-constraint-consistency-20261114.py "D:\Path\To\new-output.zip" --strict-7dbms
```

The archive acceptance requires **seven** complete cohorts, each with 356 per-table SQL files, 573 FK statements, and a complete run-all; correct Canonical 356/2,418/573/255; unique constraint names once per table; the five expected `PARTY_ID` target corrections; and `manifest.requestStatus=SUCCESS` with zero blocked/failed artifacts. The previous ZIP (`13:34:57`) correctly fails this gate; it is pre-patch evidence.

## Scope limits and operational notes

- This is a **delta patch**; it does not deliver a prebuilt binary, and does not repair invalid EA GUIDs in the authoring model.
- Deduplication affects identical ordered-column UNIQUE constraints only. If options disagree, the import fails closed rather than silently inventing semantics.
- The parser does not auto-normalize inconsistent `DST=PK_*` text in the source XML. The source model should eventually correct those five target-key operation references and the 18 repeated GUID groups.
- Real execution on Oracle, PostgreSQL, DB2 LUW, DB2 z/OS, SQL Server, MySQL and MariaDB is **not** covered by offline Java tests.
- Do not promote to production until Windows Maven acceptance, archive verification and DBMS integration tests pass.
