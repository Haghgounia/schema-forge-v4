#!/usr/bin/env python3
"""Offline evidence gate for EA per-table validation scoping across seven DBMS.

Usage:
    py -3 scripts/verify-ea-validation-scope-20261114.py <regenerated-ea-output.zip>

Reads SQL members without extracting the ZIP. Requires only Python standard library.
For the Customer v0.6 reproduction, the expected model-wide conflict count is 18.
"""
import argparse
import json
import re
import sys
import zipfile
from collections import Counter, defaultdict
from pathlib import PurePosixPath

PLATFORMS = ('oracle', 'postgresql', 'db2luw', 'db2zos', 'mysql', 'mariadb', 'sqlserver')
FILE_RE = re.compile(r'^(?P<schema>[^.]+)\.(?P<table>.+?)_\d{8}_\d{6}_\d{3}\.[a-z0-9]+\.sql$', re.I)
ISSUE_RE = re.compile(r'\b(EA_[A-Z0-9_]+)\s+\[tables\.([A-Za-z0-9_]+)\.', re.I)
CONFLICT_RE = re.compile(r'\bEA_FK_ASSOCIATION_CONFLICT\s+\[tables\.', re.I)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('archive', help='Regenerated EA artifact ZIP after applying the code fix')
    ap.add_argument('--expected-conflicts', type=int, default=18,
                    help='Customer v0.6 expected model-wide FK association conflicts (default: 18)')
    ap.add_argument('--json-out', help='Optional path for machine-readable report')
    args = ap.parse_args(argv)
    errors = []
    dbms_stats = defaultdict(lambda: {'ddl': 0, 'run_all': 0, 'table_local_issues': 0,
                                      'foreign_issues': 0, 'run_all_conflicts': []})
    with zipfile.ZipFile(args.archive) as z:
        bad = z.testzip()
        if bad:
            errors.append('Archive CRC failed: ' + bad)
        for name in z.namelist():
            if not name.endswith('.sql'):
                continue
            parts = PurePosixPath(name).parts
            if len(parts) < 3 or parts[1] not in PLATFORMS:
                continue
            dbms = parts[1]
            sql = z.read(name).decode('utf-8-sig')
            stats = dbms_stats[dbms]
            if parts[0] == 'ddl':
                stats['ddl'] += 1
                match = FILE_RE.match(parts[-1])
                if not match:
                    errors.append('Unrecognized table filename: ' + name)
                    continue
                table = match.group('table').upper()
                for code, owner in ISSUE_RE.findall(sql):
                    if owner.upper() != table:
                        stats['foreign_issues'] += 1
                        if len(errors) < 25:
                            errors.append(f'{dbms}/{table}: inherited {code} for other table {owner}')
                    else:
                        stats['table_local_issues'] += 1
                if table == 'GENDERS' and CONFLICT_RE.search(sql):
                    errors.append(f'{dbms}: GENDERS contains unrelated FK association conflict')
            elif parts[0] == 'scripts' and name.endswith('.run-all.sql'):
                stats['run_all'] += 1
                total = len(CONFLICT_RE.findall(sql))
                stats['run_all_conflicts'].append(total)
                if total != args.expected_conflicts:
                    errors.append(f'{dbms}: run-all has {total} FK conflict comments, '
                                  f'expected {args.expected_conflicts}')
        for dbms in PLATFORMS:
            stats = dbms_stats[dbms]
            if stats['ddl'] == 0:
                errors.append(f'{dbms}: no table DDL found')
            if dbms != 'sqlserver' and stats['run_all'] != 1:
                errors.append(f'{dbms}: expected one run-all, found {stats["run_all"]}')
            if stats['foreign_issues']:
                errors.append(f'{dbms}: {stats["foreign_issues"]} foreign-table issue occurrences in per-table SQL')
    report = {
        'archive': args.archive,
        'expected_model_conflicts': args.expected_conflicts,
        'status': 'PASS' if not errors else 'FAIL',
        'by_dbms': dict(dbms_stats),
        'errors': errors,
    }
    print('EA seven-DBMS validation scope audit:', report['status'])
    for dbms in PLATFORMS:
        st = dbms_stats[dbms]
        print(f'  {dbms:12} tables={st["ddl"]:3} nonlocal={st["foreign_issues"]:5} '
              f'local={st["table_local_issues"]:3} run-all={st["run_all"]} '
              f'run-all-conflicts={st["run_all_conflicts"]}')
    if errors:
        for err in errors[:30]:
            print('  FAIL:', err)
    if args.json_out:
        with open(args.json_out, 'w', encoding='utf-8') as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
    return 0 if not errors else 1


if __name__ == '__main__':
    sys.exit(main())
