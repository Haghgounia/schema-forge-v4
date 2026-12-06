#!/usr/bin/env python3
"""Report per-run totals and across-run medians from R2.2 optional phase CSVs.

Standard-library only. Repeated phases are summed within each run; missing phases
are not silently treated as zero. No claims about overlapping outer timings.
"""
import argparse
import csv
import statistics
from collections import defaultdict
from pathlib import Path


def rows(path):
    with path.open(encoding='utf-8-sig', newline='') as stream:
        for record in csv.DictReader(stream):
            if record.get('outcome') != 'PASS':
                raise ValueError(f'{path}: non-PASS phase: {record}')
            yield record['phase'], float(record['elapsed_ms'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--directory', default='target/test-benchmark-r21')
    parser.add_argument('--require-internal', action='store_true',
                        help='Fail when instrumented R2.2 phases are absent from any run')
    args = parser.parse_args()
    directory = Path(args.directory)
    paths = sorted(directory.glob('phases-*.csv'))
    if len(paths) < 3:
        parser.error('Expected at least three phases-*.csv files')
    grouped = {}
    for path in paths:
        totals = defaultdict(float)
        counts = defaultdict(int)
        for phase, milliseconds in rows(path):
            totals[phase] += milliseconds
            counts[phase] += 1
        if not totals:
            parser.error(f'Empty phase report: {path}')
        grouped[path.name] = (totals, counts)
    names = sorted(set.union(*(set(t) for t, _ in grouped.values())))
    if args.require_internal:
        required = {
            'xlsx.stage.workbook.setup',
            'xlsx.stage.repository.search',
            'xlsx.stage.rows.populate',
            'xlsx.stage.summary',
            'xlsx.stage.serialize',
            'xlsx.stage.dispose',
            'candidate.stage.lexicon',
            'candidate.stage.scan.classify',
            'candidate.stage.csv',
            'candidate.stage.registration',
            'candidate.stage.summary.ledger',
        }
        missing = {filename: sorted(required - set(totals))
                   for filename, (totals, _) in grouped.items()
                   if required - set(totals)}
        if missing:
            for filename, phases in missing.items():
                print(f'MISSING INTERNAL STAGES {filename}: {", ".join(phases)}')
            parser.error('R2.2 instrumented stages absent; check source locations and profiler observer wiring')

    per_run_path = directory / 'phase-totals.csv'
    with per_run_path.open('w', newline='', encoding='utf-8') as stream:
        writer = csv.writer(stream)
        writer.writerow(('file', 'phase', 'calls', 'total_ms'))
        for file, (timings, counts) in grouped.items():
            for phase in names:
                if phase in timings:
                    writer.writerow((file, phase, counts[phase], round(timings[phase], 3)))
    summary_path = directory / 'phase-medians.csv'
    with summary_path.open('w', newline='', encoding='utf-8') as stream:
        writer = csv.writer(stream)
        writer.writerow(('phase', 'observed_runs', 'expected_runs', 'median_total_ms',
                         'min_total_ms', 'max_total_ms', 'calls_per_run'))
        for phase in names:
            observations = [(timings[phase], counts[phase]) for timings, counts in grouped.values()
                            if phase in timings]
            times = [v for v, _ in observations]
            calls = sorted(set(c for _, c in observations))
            writer.writerow((phase, len(observations), len(paths), round(statistics.median(times), 3),
                             round(min(times), 3), round(max(times), 3),
                             str(calls[0]) if len(calls) == 1 else 'VARIABLE:' + str(calls)))
    print(f'PASS: {summary_path}')
    print(f'Per-run: {per_run_path}')
    print('Important: outer phases overlap inner stage phases; do not sum nested totals.')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
