IAM Check Prose regression test hotfix

Root cause of observed ACCESS_APPROVALS assertion: test filtered canonical CHECK names
by EA source-operation CK_* prefix, but canonical normalization assigns CHK_* names.
This archive changes only the regression test to inspect all checks belonging to
its table, preserving the original SQL expression and warning assertions.
No production code or FK logic is altered.

Apply over E:\Git\schema-forge, preserving relative paths.
Then run:
cd /d E:\Git\schema-forge
mvnw.cmd clean -Dtest=EnterpriseArchitectIamCheckProseRegressionTest,EnterpriseArchitectIamTaggedFkRegressionTest,EaConstraintConsistencyRegressionTest,EaFkNameCollisionDeterministicRecoveryTest test

Status: needs Maven execution in user's environment; not a verified test pass.
