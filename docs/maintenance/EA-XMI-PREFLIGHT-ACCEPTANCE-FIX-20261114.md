# SchemaForge V4 — Customer XMI 2.1 Preflight Acceptance Script Correction

**Baseline:** `schema-forge-v4-2026-11-14-0848.zip`

## Observed failure

The Windows acceptance script reached Maven successfully and Java 21 compiled the application and tests. Maven reported:

- `EaXmiPreflightRegressionTest`: 4 tests, 0 failures, 0 errors, 1 skipped. The optional real-corpus test was not activated in the first Maven invocation.
- `EnterpriseArchitectUml21OwnedRuleRegressionTest`: 5 tests, 0 failures, 0 errors.
- `EnterpriseArchitectXmlParserTest`: 14 tests, 0 assertion failures, **2 errors** because `docs/samples/ea/ea-sample.xml` is missing.
- Overall: 23 run, 2 errors, 1 skipped, `BUILD FAILURE`.

This is a **missing historical test fixture**, not evidence of a parser exception with the user's customer model. The warning `DOCTYPE is disallowed` is expected in the negative XML security test and is not the failure.

## Correction

The updated `scripts/accept-customer-xmi-preflight-20261114.cmd`:

1. Requires the customer XMI/XML file path and checks it exists.
2. Passes `schemaforge.customer.logical.file` in the **first** Maven invocation and runs only `EaXmiPreflightRegressionTest,EnterpriseArchitectUml21OwnedRuleRegressionTest` (the appropriate independent acceptance gate).
3. Reports whether the historical EA sample is present, but does **not** falsely mark legacy regression tests as passing.
4. Retains UI `npm run typecheck` and `ea-xmi-preflight.test.mjs` checks.

The Java parser, SQL generation, API and React source are not modified by this patch.

## Apply / run on Windows CMD

Extract the ZIP to the **repository root** while preserving internal folder structure:

```bat
cd /d E:\Git\schema-forge
call scripts\accept-customer-xmi-preflight-20261114.cmd "D:\Sample-Docs\Enterprise Archicture\Bank_Mellat_Customer_Model_EA_XMI_2_1_v0_6.xmi"
```

Expected: 9 targeted Java tests executed (4 preflight + 5 UML 2.1), zero skipped, followed by UI checks; the script may display a non-blocking warning about the legacy EA sample.

To run only the backend gate without the script:

```bat
cd /d E:\Git\schema-forge
mvnw.cmd "-Dschemaforge.customer.logical.file=D:\Sample-Docs\Enterprise Archicture\Bank_Mellat_Customer_Model_EA_XMI_2_1_v0_6.xmi" "-Dtest=EaXmiPreflightRegressionTest,EnterpriseArchitectUml21OwnedRuleRegressionTest" test
```

## Separate repository packaging issue

The uploaded project source ZIP has **no** `docs/samples/ea/ea-sample.xml` and no `docs/samples/word/` examples, even though the test helper `src/test/java/com/behsazan/schemaforge/TestSamplePaths.java` points to those locations. Many old tests use the same paths. Therefore the full test suite cannot be accepted from that source ZIP alone.

Check whether the original fixtures are tracked in Git:

```bat
cd /d E:\Git\schema-forge
git ls-files -- docs/samples/ea/ea-sample.xml docs/samples/word/
git status --short -- docs/samples/
```

If they are tracked and absent in the working tree, restore **from the trusted repository revision**, after checking no local changes would be overwritten. Otherwise recover the **original historical fixtures** from a trusted source and include them in release packaging. Do not substitute a guessed or reconstructed sample simply to make a regression test pass.

Once the original EA sample is restored, run the independent legacy regression:

```bat
mvnw.cmd -Dtest=EnterpriseArchitectXmlParserTest test
```

This correction does not establish production DDL readiness for the 356-class logical customer model; logical-to-physical transformation remains a separate governance step.
