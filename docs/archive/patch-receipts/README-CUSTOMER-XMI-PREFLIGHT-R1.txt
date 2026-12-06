SchemaForge V4 - Customer Logical XMI Preflight R1 (2026-11-14)

Base: user-supplied schema-forge-v4-2026-11-01-0919.zip
Overlays retained: IAM XMI 2.1 importer, Collateral portability R1,
Windows Vite cache recovery.

This patch DOES NOT turn logical UML into deployable DDL.
It adds a read-only API and UI inspection, prevents accidental DDL generation
for non-physical inputs, and changes the legacy vague 400 diagnostic into an
actionable message. This is intentional fail-closed behavior.

Before copying over local sources, make a backup and compare changes.

Windows:
  cd /d D:\Projects\schema-forge-v4
  call scripts\accept-customer-xmi-preflight-20261114.cmd "D:\Path\To\Customer.xmi"

Then restart Spring Boot and Vite UI. Use the new 'Inspect EA/XMI type'
button for both file extensions.

Source/model details: docs/ea/CUSTOMER-LOGICAL-XMI-PREFLIGHT-20261114.md
