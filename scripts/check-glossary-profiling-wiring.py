#!/usr/bin/env python3
"""Fail-fast static sanity check for R2.2 instrumentation in Maven source roots."""
from pathlib import Path
import sys

root = Path(__file__).resolve().parent.parent
checks = {
    'src/main/java/com/behsazan/schemaforge/glossary/GlossaryXlsxExporter.java': [
        'xlsx.stage.repository.search', 'xlsx.stage.serialize', 'phaseObserver'],
    'src/main/java/com/behsazan/schemaforge/glossary/GlossaryReportWriter.java': [
        'candidate.stage.lexicon', 'candidate.stage.registration', 'phaseObserver'],
    'src/test/java/com/behsazan/schemaforge/glossary/GlossaryXlsxExportAndSpellingTest.java': [
        'TestPhaseProfiler.observer()', 'xlsx.export1003'],
    'src/test/java/com/behsazan/schemaforge/glossary/GlossaryAutomaticCandidateRegistrationTest.java': [
        'TestPhaseProfiler.observer()', 'candidate.report.write'],
    'src/test/java/com/behsazan/schemaforge/glossary/TestPhaseProfiler.java': [
        'schemaforge.test.phaseCsv', 'static void record(', 'static java.util.function.BiConsumer<String, Long> observer()'],
}
errors=[]
for relative, needles in checks.items():
    path=root/relative
    if not path.is_file():
        errors.append(f'MISSING: {relative}')
        continue
    content=path.read_text(encoding='utf-8')
    for needle in needles:
        if needle not in content:
            errors.append(f'NOT WIRED: {relative} lacks {needle!r}')
if errors:
    print('\n'.join(errors),file=sys.stderr)
    sys.exit(1)
print('PASS: R2.2 production observers, test injection, and CSV recorder present at Maven source roots.')
