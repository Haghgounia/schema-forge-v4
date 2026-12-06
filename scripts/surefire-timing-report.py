#!/usr/bin/env python3
"""Read Surefire TEST-*.xml and rank expensive suites; Python standard library only."""
import argparse
import csv
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description='Rank Surefire suites from TEST-*.xml')
    parser.add_argument('--reports', default='target/surefire-reports')
    parser.add_argument('--top', type=int, default=30)
    parser.add_argument('--csv', dest='csv_path')
    args = parser.parse_args()
    report_dir = Path(args.reports)
    paths = sorted(report_dir.glob('TEST-*.xml'))
    if not paths:
        print(f'No TEST-*.xml in {report_dir}; execute a Maven test gate first.', file=sys.stderr)
        return 2
    rows = []
    for path in paths:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as exc:
            print(f'Cannot parse {path}: {exc}', file=sys.stderr)
            return 3
        suites = [root] if root.tag.rsplit('}', 1)[-1] == 'testsuite' else list(root.findall('.//testsuite'))
        for suite in suites:
            name = suite.get('name', path.stem)
            rows.append((name, float(suite.get('time', 0)), int(suite.get('tests', 0)),
                         int(suite.get('failures', 0)), int(suite.get('errors', 0)), int(suite.get('skipped', 0))))
    rows.sort(key=lambda x: (-x[1], x[0]))
    print('Reported suite duration is not the total wall-clock build time.')
    print(f'Suites={len(rows)} tests={sum(r[2] for r in rows)} failures={sum(r[3] for r in rows)} '
          f'errors={sum(r[4] for r in rows)} skipped={sum(r[5] for r in rows)} '
          f'suite_seconds={sum(r[1] for r in rows):.3f}')
    print(f'{"Seconds":>9} {"Tests":>7} {"Skipped":>7}  Suite')
    for name, secs, tests, failures, errors, skipped in rows[:max(0, args.top)]:
        print(f'{secs:9.3f} {tests:7d} {skipped:7d}  {name}')
    if args.csv_path:
        out=Path(args.csv_path)
        out.parent.mkdir(parents=True, exist_ok=True)
        with out.open('w', encoding='utf-8-sig', newline='') as f:
            writer=csv.writer(f)
            writer.writerow(['suite', 'seconds', 'tests', 'failures', 'errors', 'skipped'])
            writer.writerows(rows)
        print(f'CSV: {out}')
    return 0

if __name__ == '__main__':
    raise SystemExit(main())
