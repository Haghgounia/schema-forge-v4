SchemaForge V4 - IAM EA XMI 2.1 tagged FK recovery patch
Base: schema-forge-v4-2026-11-17-1126.zip
Changes: strict FKColumns/PKColumns association resolution and IAM regression/negative test.
Source XML is included as a regression test fixture, not modified.
Apply by overlaying the src directory onto E:\Git\schema-forge.
Run on Windows:
  cd /d E:\Git\schema-forge
  mvnw.cmd -Dtest=EnterpriseArchitectIamTaggedFkRegressionTest,EaConstraintConsistencyRegressionTest,EaFkNameCollisionDeterministicRecoveryTest test
Validation status: static structural verification confirms 35/35 unambiguous mappings; Maven unavailable in authoring environment due to inability to download Maven 3.9.9. No Java test PASS is claimed.
