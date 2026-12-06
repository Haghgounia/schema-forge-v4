#!/usr/bin/env python3
"""SchemaForge Customer v0.6 FK-collision acceptance gate (R2).

Works with both the original Matched XMI (540 FKs, 40 recovered-name warnings)
and subsequently fixed combined Customer XMI files (possibly 573 FKs).
Pass --expected-fks for strict exact-count acceptance of a known input cohort.
The default checks the accepted 540-FK minimum and full reference graph.
This is an offline static gate, NOT execution on a live DBMS.

Usage: py -3 scripts/verify-ea-fk-collision-20261114.py OUTPUT.zip --expected-fks 573
"""
import argparse
import hashlib
import json
import re
import sys
import zipfile
from collections import Counter
from pathlib import PurePosixPath

PLATFORMS = ('oracle', 'postgresql', 'db2luw', 'db2zos', 'mysql', 'mariadb', 'sqlserver')
CONFLICT = re.compile(r'\bEA_FK_ASSOCIATION_CONFLICT\b')
RECOVERED = re.compile(r'\bEA_FK_SOURCE_NAME_COLLISION_RECOVERED\b')
OWNER = re.compile(r'\bEA_[A-Z0-9_]+\s+\[tables\.([A-Z0-9_]+)\.', re.I)
DDL_FILENAME = re.compile(r'^XCIF\.(.+?)_\d{8}_\d{6}_\d{3}\.[a-z0-9]+\.sql$', re.I)


def audit(path, expected_fks=None, expected_recoveries=None, minimum_fks=540):
    problems = []
    stats = {}
    with zipfile.ZipFile(path) as archive:
        bad = archive.testzip()
        if bad:
            problems.append('ZIP CRC failed: ' + bad)
        names = set(archive.namelist())
        manifest = json.loads(archive.read('manifest.json'))
        canonical_files = [p for p in names if p.startswith('model/') and p.endswith('.schema.json')]
        if len(canonical_files) != 1:
            problems.append(f'Expected exactly one canonical schema, found {len(canonical_files)}')
            return problems, stats
        canonical = json.loads(archive.read(canonical_files[0]))
        tables = canonical['schema']['tables']
        table_map = {t['name']: t for t in tables}
        fks = [(t['name'], fk) for t in tables for fk in t.get('foreignKeys', [])]
        stats.update(tables=len(tables), columns=sum(len(t.get('columns', [])) for t in tables),
                     foreign_keys=len(fks), validation=manifest.get('validation', {}))
        if len(tables) != 356 or len(table_map) != 356:
            problems.append(f'Expected 356 unique tables, got {len(tables)} / {len(table_map)}')
        if expected_fks is not None:
            if len(fks) != expected_fks:
                problems.append(f'Expected {expected_fks} physical FK objects, found {len(fks)}')
        elif len(fks) < minimum_fks:
            problems.append(f'Expected at least {minimum_fks} physical FK objects, found {len(fks)}')
        for table, fk in fks:
            target = fk['referencedTable'].split('.')[-1]
            if target not in table_map:
                problems.append(f'Unresolved FK table: {table}.{fk["name"]} -> {target}')
                continue
            target_table = table_map[target]
            ref_columns = fk['referencedColumns']
            target_columns = {col['name'] for col in target_table['columns']}
            if not set(ref_columns).issubset(target_columns):
                problems.append(f'Unresolved FK column: {table}.{fk["name"]}')
            keys = [target_table['primaryKey']['columns']] if target_table.get('primaryKey') else []
            keys += [uk['columns'] for uk in target_table.get('uniqueKeys', [])]
            if ref_columns not in keys:
                problems.append(f'FK not referencing a PK/UK: {table}.{fk["name"]}')
        for table in tables:
            n = [fk['name'] for fk in table.get('foreignKeys', [])]
            if len(n) != len(set(n)):
                problems.append('Duplicate FK constraint names in ' + table['name'])
        recovery_warning_count = manifest.get('validation', {}).get('recoveryWarningCount')
        stats['recovery_warning_count'] = recovery_warning_count
        if expected_recoveries is not None and recovery_warning_count != expected_recoveries:
            problems.append(f'Expected {expected_recoveries} recovery warnings in Manifest, '
                            f'found {recovery_warning_count}')
        # Check digest for every generated file with declared integrity.
        integrity_checked = 0
        for record in manifest.get('artifacts', []):
            info = record.get('integrity')
            member = record.get('path')
            if not info or not member or record.get('status') != 'GENERATED':
                continue
            if member not in names:
                problems.append('Missing manifested artifact: ' + member)
                continue
            blob = archive.read(member)
            integrity_checked += 1
            if (hashlib.sha256(blob).hexdigest() != info.get('sha256')
                    or len(blob) != info.get('sizeBytes')):
                problems.append('Digest/size mismatch: ' + member)
        stats['integrity_checked'] = integrity_checked
        blocked = [a for a in manifest.get('artifacts', []) if a.get('status') == 'BLOCKED']
        for platform in PLATFORMS:
            platform_blocked = [a for a in blocked
                                if str(a.get('platform', '')).lower() == platform]
            if platform != 'sqlserver' and platform_blocked:
                problems.append(f'{platform}: unexpected blocked artifacts ({len(platform_blocked)})')
            ddl_members = [n for n in names if n.startswith(f'ddl/{platform}/') and n.endswith('.sql')]
            run_all = [n for n in names if n.startswith(f'scripts/{platform}/')
                       and n.endswith('.run-all.sql')]
            nonlocal_count = 0
            conflict_count = 0
            recovered_count = 0
            for name in ddl_members:
                sql = archive.read(name).decode('utf-8-sig')
                match = DDL_FILENAME.match(PurePosixPath(name).name)
                if not match:
                    problems.append('Unrecognized DDL filename: ' + name)
                    continue
                owner = match.group(1).upper()
                nonlocal_count += sum(1 for path_owner in OWNER.findall(sql)
                                      if path_owner.upper() != owner)
                conflict_count += len(CONFLICT.findall(sql))
                recovered_count += len(RECOVERED.findall(sql))
            run_fk = None
            run_rec = None
            run_conf = None
            if len(run_all) == 1:
                script = archive.read(run_all[0]).decode('utf-8-sig')
                run_fk = len(re.findall(r'\bFOREIGN\s+KEY\s*\(', script, re.I))
                run_rec = len(RECOVERED.findall(script))
                run_conf = len(CONFLICT.findall(script))
            stats[platform] = {
                'ddl_count': len(ddl_members), 'run_all_count': len(run_all),
                'nonlocal_issues': nonlocal_count,
                'conflict_in_ddl': conflict_count, 'recoveries_in_ddl': recovered_count,
                'run_all_fks': run_fk, 'run_all_recoveries': run_rec,
                'run_all_conflicts': run_conf}
            expected_ddl = 356 - sum(1 for a in platform_blocked if a.get('type') == 'DDL')
            expected_run = 1 - sum(1 for a in platform_blocked if a.get('type') == 'RUN_SCRIPT')
            if expected_ddl < 0 or expected_run not in (0, 1):
                problems.append(f'{platform}: invalid blocked artifact inventory')
            if len(ddl_members) != expected_ddl:
                problems.append(f'{platform}: DDL count={len(ddl_members)}, expected {expected_ddl}')
            if len(run_all) != expected_run:
                problems.append(f'{platform}: run-all count={len(run_all)}, expected {expected_run}')
            if nonlocal_count or conflict_count:
                problems.append(f'{platform}: unrelated issues={nonlocal_count}, conflicts={conflict_count}')
            if run_fk is not None and run_fk != len(fks):
                problems.append(f'{platform}: run-all FK count={run_fk}, '
                                f'expected canonical count {len(fks)}')
            if run_all and run_conf:
                problems.append(f'{platform}: unresolved FK association conflicts in run-all={run_conf}')
            if run_all and expected_recoveries is not None and run_rec != expected_recoveries:
                problems.append(f'{platform}: run-all recovery warnings={run_rec}, '
                                f'expected {expected_recoveries}')
            if run_all and recovery_warning_count is not None and run_rec > recovery_warning_count:
                problems.append(f'{platform}: run-all recovered-name warnings exceed Manifest count')
        # A known SQL Server FK type mismatch can block its table and run-all;
        # the corrected XMI may legitimately eliminate that blocker. Do not
        # silently allow unrelated platform blockers.
        stats['blocked'] = [{'platform': a.get('platform'), 'logicalName': a.get('logicalName'),
                             'reason': a.get('outcomeReason')} for a in blocked]
        sql_blocked = [a for a in blocked if str(a.get('platform', '')).lower() == 'sqlserver']
        if len(sql_blocked) not in (0, 2):
            problems.append(f'Expected either 0 or the 2 known SQL Server blockers, '
                            f'found {len(sql_blocked)}')
        if sql_blocked and any('SQLSERVER_FK_TYPE_MISMATCH' not in a.get('outcomeReason', '')
                               for a in sql_blocked):
            problems.append('Unexpected reason for SQL Server blocked artifact')
    return problems, stats


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('archive')
    ap.add_argument('--json-out')
    ap.add_argument('--expected-fks', type=int, help='Require an exact known cohort FK count')
    ap.add_argument('--expected-recoveries', type=int,
                    help='Require an exact recovered-name warning count')
    ap.add_argument('--minimum-fks', type=int, default=540,
                    help='Minimum accepted FK count when --expected-fks is omitted (default: 540)')
    args = ap.parse_args()
    try:
        problems, stats = audit(args.archive, expected_fks=args.expected_fks,
                                expected_recoveries=args.expected_recoveries,
                                minimum_fks=args.minimum_fks)
    except (OSError, zipfile.BadZipFile, ValueError, KeyError) as exc:
        print('FAIL:', exc)
        return 2
    print('SchemaForge EA FK Collision Recovery:', 'PASS' if not problems else 'FAIL')
    print('canonical tables=', stats.get('tables'), 'columns=', stats.get('columns'),
          'FKs=', stats.get('foreign_keys'), 'recovery warnings=', stats.get('recovery_warning_count'),
          'integrity verified=', stats.get('integrity_checked'))
    for dbms in PLATFORMS:
        row = stats.get(dbms, {})
        print(f'  {dbms:12s}: DDL={row.get("ddl_count")}, run-all FKs={row.get("run_all_fks")}, '
              f'nonlocal={row.get("nonlocal_issues")}, old conflicts={row.get("conflict_in_ddl")}')
    if problems:
        for problem in problems[:40]:
            print('FAIL:', problem)
    if args.json_out:
        with open(args.json_out, 'w', encoding='utf-8') as stream:
            json.dump({'status': 'PASS' if not problems else 'FAIL', 'problems': problems,
                       'metrics': stats}, stream, ensure_ascii=False, indent=2)
    return 0 if not problems else 1

if __name__ == '__main__':
    sys.exit(main())
