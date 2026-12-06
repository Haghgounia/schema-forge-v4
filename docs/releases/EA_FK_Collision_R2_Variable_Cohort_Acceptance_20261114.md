# SchemaForge V4 — EA FK Collision R2: Cohort-aware Acceptance Gate

**Date:** 2026-11-14  
**Scope:** Acceptance test / Windows acceptance wrapper / ZIP auditor ONLY.  
**Main Java parser and generators:** unchanged from R1.

## Why R1's Windows run failed

The R1 test `EaFkNameCollisionDeterministicRecoveryTest.customerModelRegressionWhenPathIsProvided` asserted `540` physical foreign keys and `40` recovered-operation-name warnings for *every* externally supplied XMI. These values belong to the earlier `Bank_Mellat_Customer_EA_XMI_1_1_Matched_v0_6.xml`, **not** to arbitrary later Customer XMI revisions. The user invoked R1 on `Bank_Mellat_Customer_All_EA_FK_Fixed_v0_6.xml`; parser reported **573**, so the R1 integration test failed at the hard-coded `540` assertion. The later `40` warning assertion was not executed.

This is an invalid regression-fixture assumption; the observed `573` is not, by itself, evidence that the parser produced incorrect foreign keys. The revised XMI file is available on the user's Windows machine but was **not provided for independent source-level audit**, so the extra 33 FKs cannot yet be certified as correct.

## R2 changes

1. Keep the **356-table** Customer v0.6 cohort check and **540 FK minimum floor**.
2. Allow `schemaforge.ea.expectedFkCount` and `schemaforge.ea.expectedRecoveredCount` to impose strict counts for a known XMI revision.
3. Always require zero `EA_FK_ASSOCIATION_CONFLICT` and zero `EA_FK_ASSOCIATION_STRUCTURAL_MATCH_AMBIGUOUS` recovery issues.
4. Inspect every FK for per-table unique constraint name, resolvable target table, resolvable target columns and referenced **PK or UK**. A higher FK total alone cannot pass invalid references.
5. Print the actual parsed FK and recovery-warning metrics in test output.
6. The CMD wrapper accepts arguments: `input.xml [expectedFkCount] [expectedRecoveredWarningCount]` and passes expected values to JUnit.
7. The ZIP auditor accepts `--expected-fks`, `--expected-recoveries` (optional), or defaults to `--minimum-fks 540`. For run-all, it compares its FK count with the **actual Canonical FK count**, not 540. It derives SQL Server's expected file counts from manifested blocked artifacts (0 or the known 2), rather than assuming a blocker always remains.

## R2 expected test commands

**User's revised Customer XMI:**

```cmd
cd /d E:\Git\schema-forge
call scripts\accept-ea-fk-collision-20261114.cmd "D:\Sample-Docs\Enterprise Archicture\Bank_Mellat_Customer_All_EA_FK_Fixed_v0_6.xml" 573
```

After successful regeneration of ZIP from the same XMI:

```cmd
py -3 scripts\verify-ea-fk-collision-20261114.py "D:\path\to\new-output.zip" --expected-fks 573
```

**Earlier original Matched XMI:**

```cmd
call scripts\accept-ea-fk-collision-20261114.cmd "D:\path\to\Bank_Mellat_Customer_EA_XMI_1_1_Matched_v0_6.xml" 540 40
```

## Verification performed in this environment

- R2 Java test compiled with **JDK 21** against the same minimal project-derived offline classpath used for R1 (no Maven/JUnit runner available here).
- Original supplied `Matched_v0_6.xml` passed all **five** direct Java parser/assertion tests with strict `540 FK / 40 warnings` expectations and zero unresolved conflicts.
- Negative test explicitly requesting **573** from that **540-FK** original input correctly failed, demonstrating that exact-count acceptance still detects wrong cohorts.
- Python ZIP verifier compiled with `py_compile`. Testing against the earlier unpatched output properly failed on its 18 unresolved conflicts; this is expected and confirms fail-closed behavior.
- The latest user-fixed `All_EA_FK_Fixed_v0_6.xml` was **not uploaded** to this environment. Maven acceptance for the revised file must run on Windows.

## Remaining out-of-scope issues

- Original SQL Server FK type compatibility issue (may or may not still exist in revised XMI).
- Duplicate Unique constraints in EA and DDL.
- Cross-input Association federation after Reference / Operational split.
- Real DBMS execution / integration testing, which is not performed by these static tests.
