import FormActions from '../components/FormActions';
import FormStatus from '../components/FormStatus';
import {useEphemeralDraft} from '../useEphemeralDraft';
import { lazy, Suspense, useEffect, useState, type FormEvent } from 'react';
import { coreApi, type AuditFields, type GenerationSource, type TimestampSemantics, type EaXmiPreflightReport } from '../coreApi';
import Platforms from '../components/Platforms';
import { saveDownload, type Download } from '../transport';
import { inspectGenerationZip, MAX_ARCHIVE_BYTES, type ZipInspection } from '../zipReports';
import type { ReviewHandoff } from '../reviewHandoff';
import { generationUploadError } from '../uploadLimits';

const GenerationZipReports = lazy(() => import('../components/GenerationZipReports'));


const sources: { value: GenerationSource; name: string; accept: string; note: string }[] = [
  { value: 'word', name: 'Standard Word', accept: '.doc,.docx', note: 'یک سند استاندارد Word' },
  { value: 'legacy-word', name: 'Legacy Word', accept: '.doc,.docx', note: 'یک سند Legacy Word با Schema الزامی' },
  { value: 'legacy-word/zip', name: 'Legacy ZIP', accept: '.zip', note: 'بسته چند سند Legacy با Schema مشترک' },
  { value: 'zip', name: 'Word ZIP', accept: '.zip', note: 'بسته اسناد Word استاندارد' },
  { value: 'ea-xml', name: 'EA Physical XML / XMI', accept: '.xml,.xmi', note: 'Physical EA exports only; logical UML files can be inspected but cannot generate DDL.' },
];
export default function GenerationView({onReviewTerm, savedDownload, onDownloadChange, activeMetadataPlatform}: {
  activeMetadataPlatform?: string;
  onReviewTerm: (handoff: ReviewHandoff) => void;
  savedDownload: Download | null;
  onDownloadChange: (download: Download | null) => void;
}) {
  const [source, setSource] = useEphemeralDraft<GenerationSource>('GenerationView.source', 'word');
  const [file, setFile] = useState<File | null>(null);
  const [schema, setSchema] = useEphemeralDraft('GenerationView.schema', '');
  const [platforms, setPlatforms] = useState<string[]>(activeMetadataPlatform ? [activeMetadataPlatform] : ['oracle']);
  useEffect(() => {if (activeMetadataPlatform) setPlatforms([activeMetadataPlatform]);}, [activeMetadataPlatform]);
  const [auditFields, setAuditFields] = useEphemeralDraft<AuditFields>('GenerationView.auditFields', 'source');
  const [timestampSemantics, setTimestampSemantics] = useEphemeralDraft<TimestampSemantics>('GenerationView.timestampSemantics', 'source');
  const [identity, setIdentity] = useEphemeralDraft('GenerationView.identity', false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [eaInspection, setEaInspection] = useState<EaXmiPreflightReport | null>(null);
  const [result, setResult] = useState('');
  const [download, setDownload] = useState<Download | null>(savedDownload);
  const [inspection, setInspection] = useState<ZipInspection | null>(null);
  const [inspectionBusy, setInspectionBusy] = useState(false);
  const [inspectionError, setInspectionError] = useState('');
  useEffect(() => {
    let current = true;
    setInspection(null); setInspectionError(''); setInspectionBusy(false);
    if (!download) return;
    setInspectionBusy(true);
    inspectGenerationZip(download.blob)
      .then(data => { if (current) setInspection(data); })
      .catch(error => { if (current) setInspectionError(error instanceof Error ? error.message : 'پیش‌نمایش گزارش ممکن نبود.'); })
      .finally(() => { if (current) setInspectionBusy(false); });
    return () => { current = false; };
  }, [download]);
  const legacy = source.startsWith('legacy-word');
  const selected = sources.find(item => item.value === source)!;
  function openExistingZip(chosen: File | null) {
    if (!chosen) return;
    setError(''); setResult('');
    if (!/\.zip$/i.test(chosen.name) || chosen.size === 0) {
      setError('فایل انتخابی باید یک ZIP غیرخالی باشد.'); return;
    }
    if (chosen.size > MAX_ARCHIVE_BYTES) {
      setError('این ZIP بزرگ‌تر از سقف امن ۱۰۰ مگابایتی پیش‌نمایش مرورگر است. فایل اصلی را روی دیسک بررسی کنید.'); return;
    }
    // Local File is a Blob: no generation request, upload, credential or H2 operation.
    const offline = {filename: chosen.name, blob: chosen};
    setDownload(offline);
    onDownloadChange(offline);
    setResult(`ZIP قبلی «${chosen.name}» برای مشاهده گزارش‌ها در مرورگر باز شد؛ هیچ درخواست REST ارسال نشد.`);
  }
  function eaPreflightBlockedMessage(report: EaXmiPreflightReport): string {
    if (report.modelKind === 'LOGICAL_UML_NONPHYSICAL') {
      return `مدل ورودی UML منطقی است (${report.logicalTableCount ?? 0} logicalTable). ` +
        'مدل فیزیکی تأییدشده EA نیست؛ هیچ DDL یا Migration اجرایی تولید نشده است.';
    }
    return 'هیچ جدول فیزیکی EA در فایل شناسایی نشد؛ تولید DDL متوقف شد. ' +
      'خروجی Inspect را بررسی کرده و در صورت نیاز Physical EA XMI معتبر ارائه کنید.';
  }
  async function inspectEaFile() {
    if (source !== 'ea-xml' || !file) return;
    setError(''); setEaInspection(null);
    const sizeError = generationUploadError(file.size);
    if (sizeError) { setError(sizeError); return; }
    setBusy(true);
    try {
      const report = await coreApi.inspectEaXml(file);
      setEaInspection(report);
      if (!report.canAttemptDdlGeneration) {
        setError(eaPreflightBlockedMessage(report));
      }
    } catch (err) { setError(err instanceof Error ? err.message : 'EA/XMI preflight failed.'); }
    finally { setBusy(false); }
  }
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(''); setResult(''); setDownload(null); onDownloadChange(null); setInspection(null);
    if (!file || platforms.length === 0 || (legacy && !schema.trim())) {
      setError('فایل، DBMS و برای Legacy نام Schema الزامی‌اند.'); return;
    }
    const sizeError = generationUploadError(file.size);
    if (sizeError) { setError(sizeError); return; }
    setBusy(true);
    try {
      if (source === 'ea-xml') {
        const preflight = await coreApi.inspectEaXml(file);
        setEaInspection(preflight);
        if (!preflight.canAttemptDdlGeneration) {
          setError(eaPreflightBlockedMessage(preflight));
          return;
        }
      }
      const output = await coreApi.generate({ file, source, schema, platforms, auditFields, timestampSemantics, primaryKeyAsIdentity: identity });
      saveDownload(output);
      setDownload(output);
      onDownloadChange(output);
      setResult(`فایل «${output.filename}» دانلود شد (${output.blob.size.toLocaleString('fa-IR')} بایت). وضعیت دقیق تولید در گزارش ZIP نمایش داده می‌شود.`);
    } catch (err) { setError(err instanceof Error ? err.message : 'تولید ناموفق بود.'); }
    finally { setBusy(false); }
  }
  return <section>
    <div className="page-heading"><div><h2>تولید Artifact</h2><p>پنج مسیر رسمی REST؛ بسته ZIP نهایی توسط Backend تولید می‌شود.</p></div></div>
    <form className="panel content-panel form-stack" onSubmit={submit}>
      <div className="form-grid">
        <label className="field">نوع ورودی
          <select value={source} onChange={e => { setSource(e.target.value as GenerationSource); setFile(null); setEaInspection(null); setResult(''); setDownload(null); onDownloadChange(null); }}>
            {sources.map(item => <option key={item.value} value={item.value}>{item.name}</option>)}
          </select>
        </label>
        <label className="field grow">فایل ورودی <span className="required">*</span>
          <input key={source} type="file" accept={selected.accept} required
            aria-describedby="generation-file-help" aria-invalid={Boolean(file && generationUploadError(file.size))}
            onChange={e => {
              const chosen = e.target.files?.[0] ?? null;
              setFile(chosen);
              setEaInspection(null);
              setError(chosen ? (generationUploadError(chosen.size) ?? '') : '');
            }} />
        </label>
      </div>
      <p className="hint" id="generation-file-help">{selected.note} · حداکثر حجم فایل برای تولید: ۵۰۰ مگابایت (پیش‌فرض Backend).</p>
      {(legacy || source === 'ea-xml') && <label className="field">Schema {legacy ? '(الزامی)' : '(اختیاری؛ عدم تغییر Schemaهای EA)'}
        <input dir="ltr" required={legacy} value={schema} maxLength={128}
          onChange={e => setSchema(e.target.value)} placeholder="SCHEMA_NAME" />
      </label>}
      <Platforms selected={platforms} onChange={setPlatforms} lockedTo={activeMetadataPlatform}/>
      <div className="form-grid">
        <label className="field">Audit Fields
          <select value={auditFields} onChange={e => setAuditFields(e.target.value as AuditFields)}>
            <option value="source">source (پیشنهادی)</option>
            <option value="created-updated">created-updated</option>
            <option value="created-last-modified">created-last-modified</option>
            <option value="none">none</option>
          </select>
        </label>
        <label className="field">Timestamp Semantics
          <select value={timestampSemantics} onChange={e => setTimestampSemantics(e.target.value as TimestampSemantics)}>
            <option value="source">source (پیشنهادی)</option>
            <option value="without-time-zone">without-time-zone</option>
            <option value="with-time-zone">with-time-zone</option>
            <option value="with-local-time-zone">with-local-time-zone</option>
          </select>
        </label>
      </div>
      {source === 'ea-xml' && <label className="inline-checkbox">
        <input type="checkbox" checked={identity} onChange={e => setIdentity(e.target.checked)}/>
        تبدیل کلید اصلی به Identity (فقط در صورت نیاز صریح)
      </label>}
      <p className="hint">گزینه‌های پیش‌فرض از نوع source هستند؛ منطق تولید DDL و کنترل پلتفرم در Java باقی می‌ماند.</p>
      <section className="generation-review" aria-label="بازبینی تنظیمات قبل از تولید">
        <h3>بازبینی قبل از تولید</h3>
        <dl className="generation-review-grid">
          <div><dt>نوع ورودی</dt><dd>{selected.name}</dd></div>
          <div><dt>فایل</dt><dd dir="auto">{file?.name || 'انتخاب نشده'}</dd></div>
          <div><dt>مقصد تولید</dt><dd dir="ltr">{platforms.length ? platforms.join(', ').toUpperCase() : '—'}</dd></div>
          <div><dt>Schema</dt><dd dir="ltr">{legacy || source === 'ea-xml' ? schema.trim() || '(source/default)' : 'از سند ورودی'}</dd></div>
          <div><dt>Audit Fields</dt><dd dir="ltr">{auditFields}</dd></div>
          <div><dt>Timestamp</dt><dd dir="ltr">{timestampSemantics}</dd></div>
          {source === 'ea-xml' && <div><dt>Primary Key Identity</dt><dd>{identity ? 'فعال' : 'غیرفعال'}</dd></div>}
        </dl>
        <p className="small muted">خلاصه فوق فقط برای بازبینی است؛ هیچ درخواست جدیدی به Backend ارسال نمی‌کند.</p>
      </section>
      <FormActions busy={busy} disabled={!file || Boolean(file && generationUploadError(file.size)) || !platforms.length || (legacy && !schema.trim())}
        label="تولید و دریافت ZIP" busyLabel="در حال تولید…">
        {source === 'ea-xml' && <button className="btn secondary" type="button" disabled={busy || !file}
          onClick={inspectEaFile}>Inspect EA/XMI type</button>}
      </FormActions>
      {eaInspection && <section className="message neutral" aria-label="EA XMI preflight report">
        <strong>{eaInspection.modelKind}</strong> · {eaInspection.xmiVersion} · {eaInspection.modelName}<br />
        UML Classes: {eaInspection.umlClassCount} · Properties: {eaInspection.umlPropertyCount} ·
        UML ownedRule: {eaInspection.umlConstraintCount} · Associations: {eaInspection.umlAssociationCount} ·
        Physical EA Tables: {eaInspection.physicalTableCount} ·
        Logical EA Tables: {eaInspection.logicalTableCount ?? 0}
        <p>{eaInspection.recommendation}</p>
        <p className="small muted">UML ownedRule فقط عناصر ownedRule را می‌شمارد؛ قیود PK/UK/FK/CHECK ذخیره‌شده در EA operations در این عدد منظور نشده‌اند.</p>
      </section>}
      <FormStatus kind="error" message={error} focusOnError />
      {result && <p role="status" className="message neutral">{result}</p>}
    </form>
    <section className="panel content-panel" aria-label="باز کردن ZIP خروجی موجود">
      <label className="field">باز کردن ZIP خروجی قبلی (بدون ارسال به سرور)
        <input type="file" accept=".zip,application/zip" onChange={event => {
          openExistingZip(event.target.files?.[0] ?? null);
          event.target.value = '';
        }} />
      </label>
      <p className="hint">برای مشاهده Manifest و گزارش‌های Batch دانلودشده نیازی به تولید دوباره نیست. سقف امن خواندن ZIP در مرورگر ۱۰۰ مگابایت است؛ محدودیت مستقل آپلود به Java همچنان ۵۰۰ مگابایت باقی می‌ماند.</p>
    </section>
    {inspectionBusy && <p role="status" className="message neutral">در حال خواندن Manifest و گزارش‌های داخل ZIP در مرورگر…</p>}
    {inspectionError && <p role="alert" className="message neutral">ZIP دانلود شده است، اما گزارش در مرورگر باز نشد: {inspectionError} <button type="button" className="btn secondary" onClick={() => download && saveDownload(download)}>دریافت دوباره ZIP</button></p>}
    {inspection && download && <Suspense fallback={<p className="message neutral" role="status">در حال بارگذاری گزارش‌های ZIP…</p>}><GenerationZipReports inspection={inspection} download={download} onReviewTerm={onReviewTerm}/></Suspense>}

  </section>;
}
