#!/usr/bin/env python3
"""Repeat a fixed test cohort, preserve Maven logs, and report median timings.

No clean, no test skipping, no production changes. Python 3 standard library only.
"""
import argparse
import csv
import statistics
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

DEFAULT = 'GlossaryAutomaticCandidateRegistrationTest,GlossaryXlsxExportAndSpellingTest'

def parse_reports(root, names):
    wanted = set(names.split(','))
    output = {}
    for file in root.glob('TEST-*.xml'):
        try:
            node = ET.parse(file).getroot()
        except ET.ParseError:
            continue
        fqcn = node.attrib.get('name', '')
        name = fqcn.rsplit('.', 1)[-1]
        if name not in wanted:
            continue
        output[name] = {
            'seconds': float(node.attrib.get('time', 0)),
            'tests': int(node.attrib.get('tests', 0)),
            'failures': int(node.attrib.get('failures', 0)),
            'errors': int(node.attrib.get('errors', 0)),
            'skipped': int(node.attrib.get('skipped', 0)),
        }
    return output

def write_csv(file, rows, cols):
    with file.open('w', encoding='utf-8', newline='') as handle:
        writer = csv.DictWriter(handle, fieldnames=cols)
        writer.writeheader()
        writer.writerows(rows)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--repeats', type=int, default=3)
    p.add_argument('--tests', default=DEFAULT)
    p.add_argument('--maven', default='mvnw.cmd' if sys.platform == 'win32' else './mvnw')
    p.add_argument('--project', default='.')
    p.add_argument('--output', default='target/test-benchmark-r21')
    a = p.parse_args()
    if a.repeats < 3:
        p.error('Use at least 3 repetitions to report a median.')
    root = Path(a.project).resolve()
    out = (root / a.output).resolve()
    out.mkdir(parents=True, exist_ok=True)
    test_names = [name.strip() for name in a.tests.split(',') if name.strip()]
    if not test_names:
        p.error('No tests selected')
    rows = []
    for n in range(1, a.repeats + 1):
        phase = out / f'phases-{n:02d}.csv'
        if phase.exists():
            phase.unlink()
        cmd = [a.maven, f'-Dtest={a.tests}', f'-Dschemaforge.test.phaseCsv={phase}', 'test']
        log_file = out / f'maven-{n:02d}.log'
        print(f'Run {n}/{a.repeats}: {" ".join(cmd)}', flush=True)
        with log_file.open('w', encoding='utf-8') as stream:
            proc = subprocess.run(cmd, cwd=root, stdout=stream, stderr=subprocess.STDOUT, shell=False)
        if proc.returncode:
            print(f'FAILED run {n}: inspect {log_file}', file=sys.stderr)
            return proc.returncode
        reports = parse_reports(root / 'target' / 'surefire-reports', a.tests)
        if set(test_names) != set(reports):
            print(f'Missing report(s) in run {n}: {set(test_names) - set(reports)}', file=sys.stderr)
            return 2
        for name in test_names:
            r = reports[name]
            rows.append({'run': n, 'suite': name, **r})
            if r['failures'] or r['errors'] or r['tests'] == 0:
                print(f'Invalid suite result: {name}: {r}', file=sys.stderr)
                return 3
        print('  ' + ', '.join(f'{name}={reports[name]["seconds"]:.3f}s' for name in test_names), flush=True)
    raw = out / 'suite-timings.csv'
    write_csv(raw, rows, ['run', 'suite', 'seconds', 'tests', 'failures', 'errors', 'skipped'])
    medians = []
    for name in test_names:
        values = [r['seconds'] for r in rows if r['suite'] == name]
        medians.append({'suite': name, 'median_seconds': round(statistics.median(values), 4),
                        'min_seconds': min(values), 'max_seconds': max(values), 'repeats': len(values)})
    result = out / 'median-timings.csv'
    write_csv(result, medians, ['suite', 'median_seconds', 'min_seconds', 'max_seconds', 'repeats'])
    print(f'PASS: {result}\nRaw: {raw}\nPhase CSV: {out / "phases-01.csv"}', flush=True)
    return 0

if __name__ == '__main__':
    raise SystemExit(main())
