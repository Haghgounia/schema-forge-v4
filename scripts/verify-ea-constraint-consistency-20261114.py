#!/usr/bin/env python3
"""Audit the newly generated Customer 7-DBMS ZIP after EA Constraint Consistency R1.

Usage: py -3 scripts\verify-ea-constraint-consistency-20261114.py output.zip --strict-7dbms
No DBMS connection required. Exit 0 on PASS, 1 on an acceptance failure.
"""
import argparse
from collections import Counter
import json
import re
from pathlib import Path
from zipfile import ZipFile, BadZipFile

DBMS = ("oracle", "postgresql", "db2luw", "db2zos", "mysql", "mariadb", "sqlserver")
TABLES_WITH_UNIQUE_DEDUP = (
    "PERSONS", "ORGANIZATIONS", "BIRTH_CERTIFICATE_DETAILS", "NATIONAL_IDENTITY_CARD_DETAILS"
)
RECOVERED_FK_TARGETS = {
    "PERSON_EDUCATION_RECORDS": "PERSONS",
    "PERSON_BIRTH_PLACES": "PERSONS",
    "PERSON_LIFE_STATUSES": "PERSONS",
    "PERSON_LEGAL_CAPACITY_DECISIONS": "PERSONS",
    "LEGAL_ENTITY_INCORPORATION_REQUESTS": "ORGANIZATIONS",
}


def fk_target_is_party_id(table):
    return lambda fk: (fk.get("columns") == ["PARTY_ID"]
                       and fk.get("referencedColumns") == ["PARTY_ID"]
                       and str(fk.get("referencedTable", "")).upper() == f"XCIF.{table}")


def check_zip(path, strict):
    errors = []
    with ZipFile(path) as archive:
        names = archive.namelist()
        bad_file = archive.testzip()
        if bad_file is not None:
            errors.append("Corrupt ZIP member: " + bad_file)
        model_files = [name for name in names if name.startswith("model/") and name.endswith(".schema.json")]
        if len(model_files) != 1:
            raise ValueError(f"Expected 1 canonical schema JSON; found {len(model_files)}")
        canonical = json.loads(archive.read(model_files[0]))
        tables = canonical.get("schema", {}).get("tables", [])
        by_name = {table["name"].upper(): table for table in tables}
        if len(tables) != 356 or len(by_name) != 356:
            errors.append(f"Table coverage: {len(tables)} tables, {len(by_name)} unique names; expected 356")
        columns = sum(len(t.get("columns", [])) for t in tables)
        fks = sum(len(t.get("foreignKeys", [])) for t in tables)
        unique_keys = sum(len(t.get("uniqueKeys", [])) for t in tables)
        for actual, expected, kind in [(columns, 2418, "columns"), (fks, 573, "foreign keys"),
                                        (unique_keys, 255, "unique keys")]:
            if actual != expected:
                errors.append(f"Canonical {kind}: {actual}; expected {expected}")
        print(f"[CANONICAL] tables={len(tables)} columns={columns} foreignKeys={fks} uniqueKeys={unique_keys}")
        for t in tables:
            colsigs = [tuple(c.upper() for c in uk.get("columns", [])) for uk in t.get("uniqueKeys", [])]
            namesigs = [uk["name"].upper() for uk in t.get("uniqueKeys", [])]
            if len(colsigs) != len(set(colsigs)) or len(namesigs) != len(set(namesigs)):
                errors.append(f"Duplicate canonical unique constraint: {t['name']}")
        for source, target in RECOVERED_FK_TARGETS.items():
            t = by_name.get(source)
            if not t or not any(fk_target_is_party_id(target)(fk) for fk in t.get("foreignKeys", [])):
                errors.append(f"Missing recovered FK: {source}.PARTY_ID -> {target}.PARTY_ID")

        manifest = json.loads(archive.read("manifest.json"))
        status = manifest.get("requestStatus", "UNKNOWN")
        outcomes = manifest.get("artifactOutcomes", {})
        print(f"[MANIFEST] status={status} blocked={outcomes.get('blocked')} failed={outcomes.get('failed')}")
        if strict and (status != "SUCCESS" or outcomes.get("blocked", 0) != 0
                       or outcomes.get("failed", 0) != 0):
            errors.append("Manifest is not complete SUCCESS; remaining blocked/failed artifacts")

        for dbms in DBMS:
            prefix = f"ddl/{dbms}/"
            ddl_names = [name for name in names if name.startswith(prefix) and name.endswith(".sql")]
            run_all = [name for name in names if name.startswith(f"scripts/{dbms}/")
                       and name.endswith(".run-all.sql")]
            total_fk_statements = 0
            for name in ddl_names:
                sql = archive.read(name).decode("utf-8-sig", "replace")
                total_fk_statements += len(re.findall(r"\bFOREIGN\s+KEY\s*\(", sql, re.I))
            print(f"[DDL] dbms={dbms} tables={len(ddl_names)} fkStatements={total_fk_statements} "
                  f"runAll={len(run_all)}")
            if strict and (len(ddl_names) != 356 or len(run_all) != 1 or total_fk_statements != 573):
                errors.append(f"Incomplete DBMS {dbms}: {len(ddl_names)} per-table DDL, "
                              f"{len(run_all)} run-all, {total_fk_statements} foreign keys")
            for table in TABLES_WITH_UNIQUE_DEDUP:
                matching = [name for name in ddl_names if
                            re.search(rf"[./]{table}(?:_|\.)", name, re.I)]
                if len(matching) != 1:
                    if strict:
                        errors.append(f"Missing or duplicate DDL file for {dbms}/{table}")
                    continue
                normalized = archive.read(matching[0]).decode("utf-8-sig", "replace")
                normalized = re.sub(r"[`\"\[\]]", "", normalized)
                constraints = re.findall(r"\bCONSTRAINT\s+(\w+)\s+UNIQUE\s*\(", normalized, re.I)
                repeated = [x for x, count in Counter(s.upper() for s in constraints).items() if count > 1]
                if repeated:
                    errors.append(f"Duplicate rendered UNIQUE in {dbms}/{table}: {repeated}")
            for source, target in RECOVERED_FK_TARGETS.items():
                matching = [name for name in ddl_names if
                            re.search(rf"[./]{source}(?:_|\.)", name, re.I)]
                if len(matching) != 1:
                    if strict:
                        errors.append(f"Missing or duplicate DDL file for {dbms}/{source}")
                    continue
                sql = archive.read(matching[0]).decode("utf-8-sig", "replace")
                sql = re.sub(r"[`\"\[\]]", "", sql)
                pattern = rf"\bFOREIGN\s+KEY\s*\(\s*PARTY_ID\s*\)\s+REFERENCES\s+(?:\w+\.)?{target}\s*\(\s*PARTY_ID\s*\)"
                if not re.search(pattern, sql, re.I):
                    errors.append(f"Incorrect generated FK destination in {dbms}/{source}")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip", type=Path)
    parser.add_argument("--strict-7dbms", action="store_true",
                        help="Require 356 DDLs, 573 FK statements and run-all for every DBMS")
    args = parser.parse_args()
    if not args.zip.is_file():
        parser.error(f"ZIP not found: {args.zip}")
    try:
        errors = check_zip(args.zip, args.strict_7dbms)
    except (BadZipFile, ValueError, KeyError, OSError, json.JSONDecodeError) as error:
        print("[FAIL]", type(error).__name__, error)
        raise SystemExit(1)
    if errors:
        print(f"[FAIL] {len(errors)} acceptance issue(s):")
        for e in errors[:40]:
            print("  -", e)
        raise SystemExit(1)
    print("[PASS] EA Constraint Consistency R1 ZIP acceptance"
          + (" (all seven DBMS complete)" if args.strict_7dbms else " (canonical + available DDL)"))

if __name__ == "__main__":
    main()
