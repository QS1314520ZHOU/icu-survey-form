import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { SurveyApiService } from './survey-api.service';
import {
  AutofillResponse,
  IndicatorDetail,
  ProgressInfo,
  SurveyField,
  SurveySection,
} from './survey.types';

interface FieldState {
  value: string;
  autoFilled: boolean;
  autoSource: string;
}

interface SmartCarePatient {
  deptCode?: string;
  deptCode2?: string;
  deptName?: string;
  deptName2?: string;
  dept?: string;
  [key: string]: unknown;
}

interface HostMessage {
  type?: string;
  patient?: SmartCarePatient;
  account?: unknown;
  token?: unknown;
}

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, FormsModule],
  templateUrl: './app.component.html',
  styleUrl: './app.component.css',
})
export class AppComponent implements OnInit, OnDestroy {
  private readonly api = inject(SurveyApiService);

  readonly meta = signal<{ formId: string; formName: string; version: string; source: string }>({
    formId: 'P01',
    formName: '重症医学专业调查表',
    version: 'ncis1',
    source: 'NCIS 填报导出',
  });
  readonly sections = signal<SurveySection[]>([]);
  readonly values = signal<Record<string, FieldState>>({});
  readonly period = signal<string>(this.defaultPeriod());
  readonly deptCode = signal<string>('all');
  readonly autofilling = signal(false);
  readonly saving = signal(false);
  readonly lastSavedAt = signal('');
  readonly activeSection = signal('S2');
  readonly searchQuery = signal('');
  readonly filterMode = signal<'all' | 'missing' | 'auto'>('all');
  readonly showSkipped = signal(false);
  readonly dirty = signal(false);
  readonly loadError = signal(false);
  readonly fieldNotes = signal<Record<string, string>>({});
  readonly fieldIndicators = signal<Record<string, { indicator: string; part: string }>>({});
  readonly snapshotStale = signal(false);

  // 指标明细抽屉
  readonly detailField = signal<SurveyField | null>(null);
  readonly detail = signal<IndicatorDetail | null>(null);
  readonly detailLoading = signal(false);
  readonly detailPart = signal<'numerator' | 'denominator'>('numerator');
  readonly paramEdits = signal<Record<string, number>>({});
  readonly includedIds = signal<Set<string>>(new Set());
  readonly excludeReasons = signal<Record<string, string>>({});
  readonly toastMsg = signal('');
  readonly toastOk = signal(true);

  readonly progress = computed<ProgressInfo>(() => this.calcProgress());
  readonly missingCount = computed(() => this.progress().total - this.progress().filled);
  readonly autoCount = computed(() => {
    const map = this.values();
    return Object.keys(map).filter((code) => map[code].autoFilled && this.isFilled(code, map))
      .length;
  });
  /** S1 不单独成区也不再展示（默认设有重症医学科）；主区与导航只剩 S2–S5 */
  readonly mainSections = computed(() => this.sections().filter((s) => s.id !== 'S1'));
  readonly visibleCount = computed(() =>
    this.mainSections().reduce((sum, s) => sum + this.visibleFields(s).length, 0)
  );

  private toastTimer: ReturnType<typeof setTimeout> | null = null;
  private booted = false;
  private bootGen = 0;
  private boundScroll = false;
  private boundMessage = false;
  private hostPatient: SmartCarePatient | null = null;

  ngOnInit(): void {
    this.bindWindowEvents();
    this.bindHostMessage();
    this.applyUrlDept();
    this.notifyHostReady();
    void this.boot();
  }

  ngOnDestroy(): void {
    this.unbindWindowEvents();
    this.unbindHostMessage();
    if (this.toastTimer) {
      clearTimeout(this.toastTimer);
    }
  }

  sectionTotal(s: SurveySection): number {
    return s.fields.filter((f) => !f.skip).length;
  }

  sectionFilled(s: SurveySection): number {
    const map = this.values();
    return s.fields.filter((f) => !f.skip && this.isFilled(f.code, map)).length;
  }

  isFilled(code: string, map = this.values()): boolean {
    const st = map[code];
    if (!st) return false;
    const v = st.value;
    return v !== undefined && v !== null && String(v).trim() !== '';
  }

  isAutoFilled(code: string): boolean {
    const st = this.values()[code];
    return !!st?.autoFilled && this.isFilled(code);
  }

  autoSource(code: string): string {
    return this.values()[code]?.autoSource || '';
  }

  visibleFields(s: SurveySection): SurveyField[] {
    const q = this.searchQuery().trim().toLowerCase();
    const mode = this.filterMode();
    return s.fields.filter((f) => {
      if (f.skip && !this.showSkipped()) return false;
      if (mode === 'missing' && (f.skip || this.isFilled(f.code))) return false;
      if (mode === 'auto' && !this.isAutoFilled(f.code)) return false;
      if (q && !`${f.code} ${f.name}`.toLowerCase().includes(q)) return false;
      return true;
    });
  }

  clearFilters(): void {
    this.searchQuery.set('');
    this.filterMode.set('all');
  }

  jumpToFirstMissing(): void {
    for (const s of this.mainSections()) {
      const target = s.fields.find((f) => !f.skip && !this.isFilled(f.code));
      if (!target) continue;
      this.clearFilters();
      this.activeSection.set(s.id);
      setTimeout(() => {
        const el = document.getElementById(`field-${target.code}`);
        el?.scrollIntoView({ behavior: 'smooth', block: 'center' });
        el?.querySelector<HTMLElement>('input, textarea')?.focus({ preventScroll: true });
      }, 60);
      return;
    }
    this.showToast('全部已填完');
  }

  setValue(code: string, v: string | number | null): void {
    this.dirty.set(true);
    const next = v === null || v === undefined ? '' : String(v);
    this.values.update((map) => {
      const cur = map[code] ?? { value: '', autoFilled: false, autoSource: '' };
      return {
        ...map,
        [code]: { ...cur, value: next, autoFilled: false },
      };
    });
  }

  onRadioChange(code: string, opt: string): void {
    this.setValue(code, opt);
  }

  scrollToSection(id: string): void {
    this.activeSection.set(id);
    if (!document.getElementById(`survey-${id}`)) {
      this.clearFilters();
    }
    setTimeout(() => {
      document
        .getElementById(`survey-${id}`)
        ?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }, 60);
  }

  async runAutofill(force = false): Promise<number> {
    if (force && this.dirty()
      && !window.confirm('自动填充将覆盖当前已填内容（已确认纳入的除外），继续？')) {
      return 0;
    }
    this.autofilling.set(true);
    const gen = this.bootGen;
    try {
      const before = this.snapshotValues();
      const res = await this.api
        .getAutofill(this.period(), this.deptCode(), force)
        .toPromise();
      if (gen !== this.bootGen) return 0;
      this.applyAutofill(res, force);
      const after = this.snapshotValues();
      let changed = 0;
      for (const code of Object.keys(after)) {
        if (String(after[code] ?? '') !== String(before[code] ?? '')) changed += 1;
      }
      if (res?.notes) this.fieldNotes.set(res.notes);
      if (res && res.has_data === false) {
        this.showToast('本期暂无自动填充数据，请人工填报', false);
      } else {
        this.showToast(changed > 0 ? `已填充 ${changed} 项` : '无新增');
      }
      return changed;
    } catch (e) {
      this.showToast(this.errorDetail(e, '自动填充失败'), false);
      return 0;
    } finally {
      this.autofilling.set(false);
    }
  }

  async save(): Promise<void> {
    this.saving.set(true);
    try {
      const map = this.values();
      const values: Record<string, unknown> = {};
      const autoSources: Record<string, string> = {};
      for (const code of Object.keys(map)) {
        values[code] = map[code].value;
        if (map[code].autoFilled && map[code].autoSource) {
          autoSources[code] = map[code].autoSource;
        }
      }
      const res = await this.api
        .saveForm({
          form_id: this.meta().formId,
          dept_code: this.deptCode(),
          period: this.period(),
          values,
          auto_sources: autoSources,
        })
        .toPromise();
      if (res && res.success === false) {
        this.showToast(res.error || '保存失败', false);
        return;
      }
      this.lastSavedAt.set(this.formatLocalTime(res?.updated_at));
      this.dirty.set(false);
      this.showToast(`已保存 ${this.period()}`);
    } catch (e) {
      this.showToast(this.errorDetail(e, '保存失败'), false);
    } finally {
      this.saving.set(false);
    }
  }

  exportJson(): void {
    const map = this.values();
    const values: Record<string, unknown> = {};
    const autoSources: Record<string, string> = {};
    for (const code of Object.keys(map)) {
      values[code] = map[code].value;
      if (map[code].autoFilled && map[code].autoSource) {
        autoSources[code] = map[code].autoSource;
      }
    }
    const payload = {
      schema: 'icu-survey-form',
      version: 1,
      form_id: this.meta().formId,
      form_name: this.meta().formName,
      period: this.period(),
      exported_at: new Date().toISOString(),
      values,
      auto_sources: autoSources,
    };
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    const ts = new Date().toISOString().slice(0, 10);
    a.href = url;
    a.download = `${this.meta().formName}_${ts}.json`;
    a.click();
    URL.revokeObjectURL(url);
    this.showToast('已导出');
  }

  importJson(ev: Event): void {
    const input = ev.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      try {
        const data = JSON.parse(String(reader.result || ''));
        if (data?.schema && data.schema !== 'icu-survey-form') {
          this.showToast('导入失败：不是调查表导出文件', false);
          return;
        }
        if (data?.period && data.period !== this.period()
          && !window.confirm(`导入文件是 ${data.period} 的填报，当前月份是 ${this.period()}，仍要导入到当前月份？`)) {
          return;
        }
        const vals = data?.values || data;
        if (!vals || typeof vals !== 'object') {
          this.showToast('导入失败', false);
          return;
        }
        this.applyValues(vals as Record<string, unknown>);
        if (data?.auto_sources) {
          this.applyAutoSources(data.auto_sources as Record<string, string>);
        }
        this.dirty.set(true);
        this.showToast('已导入');
      } catch {
        this.showToast('导入失败', false);
      }
    };
    reader.readAsText(file);
  }

  /** 左右切换月份；不允许切到未来月份 */
  shiftMonth(delta: number): void {
    const [y, m] = this.period().split('-').map(Number);
    if (!y || !m) return;
    const d = new Date(y, m - 1 + delta, 1);
    const next = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
    if (next > this.defaultPeriod()) return;
    if (!this.confirmLeave()) return;
    this.period.set(next);
    void this.reloadForPeriod();
  }

  readonly canShiftNext = computed(() => this.period() < this.defaultPeriod());

  onPeriodInput(next: string): void {
    if (!next || next === this.period()) return;
    if (next > this.defaultPeriod()) {
      this.showToast('不能填报未来月份', false);
      this.period.set(this.period());
      return;
    }
    if (!this.confirmLeave()) return;
    this.period.set(next);
    void this.reloadForPeriod();
  }

  private confirmLeave(): boolean {
    return !this.dirty()
      || window.confirm('当前月份有未保存的修改，切换月份将放弃这些修改，继续？');
  }

  /** 切月：先读该月已保存填报，再自动填充，避免串月 */
  private async reloadForPeriod(): Promise<void> {
    const gen = ++this.bootGen;
    this.initValues(this.sections());
    this.lastSavedAt.set('');
    this.dirty.set(false);
    await this.loadFromBackend(gen);
    if (gen !== this.bootGen) return;
    await this.runAutofill(false);
    this.dirty.set(false);
  }

  /** 明细入口以表单定义的字段-指标映射为准，自动填充无数据时也能打开 */
  indicatorOf(code: string): string | null {
    const fromDef = this.fieldIndicators()[code]?.indicator;
    if (fromDef) return fromDef;
    const m = this.autoSource(code).match(/^indicator:([^:]+):(numerator|denominator)/);
    return m ? m[1] : null;
  }

  private partOf(code: string): 'numerator' | 'denominator' {
    const fromDef = this.fieldIndicators()[code]?.part;
    if (fromDef === 'numerator' || fromDef === 'denominator') return fromDef;
    return this.autoSource(code).includes(':denominator') ? 'denominator' : 'numerator';
  }

  async openDetail(f: SurveyField): Promise<void> {
    const indicator = this.indicatorOf(f.code);
    if (!indicator) return;
    const part = this.partOf(f.code);
    this.detailPart.set(part as 'numerator' | 'denominator');
    this.detailField.set(f);
    this.detail.set(null);
    await this.loadDetail(indicator);
  }

  private async loadDetail(indicator: string): Promise<void> {
    this.detailLoading.set(true);
    try {
      const res = await this.api
        .getIndicatorDetail(indicator, this.period(), this.deptCode(), this.detailPart())
        .toPromise();
      if (!res) return;
      this.detail.set(res);
      this.paramEdits.set({ ...res.algorithm.params });
      const patientIds = new Set(res.patients.map((pt) => pt.id));
      const stale = !!res.snapshot
        && res.snapshot.algorithm_version !== res.algorithm.version;
      this.snapshotStale.set(stale);
      const included = new Set<string>(
        (!stale && res.snapshot?.included
          ? res.snapshot.included.filter((id) => patientIds.has(id))
          : res.patients.map((pt) => pt.id))
      );
      this.includedIds.set(included);
      const reasons: Record<string, string> = {};
      if (!stale) {
        for (const ex of res.snapshot?.excluded ?? []) {
          if (patientIds.has(ex.id)) reasons[ex.id] = ex.reason;
        }
      }
      this.excludeReasons.set(reasons);
    } catch (e) {
      this.showToast(this.errorDetail(e, '指标明细加载失败'), false);
    } finally {
      this.detailLoading.set(false);
    }
  }

  closeDetail(): void {
    this.detailField.set(null);
    this.detail.set(null);
  }

  setParam(key: string, v: string | number | null): void {
    const num = v === null || v === '' ? NaN : Number(v);
    this.paramEdits.update((m) => ({ ...m, [key]: num }));
  }

  async saveAlgorithm(): Promise<void> {
    const d = this.detail();
    if (!d) return;
    const params: Record<string, number> = {};
    for (const p of d.params) {
      const v = this.paramEdits()[p.key];
      if (v === undefined || Number.isNaN(v)) {
        this.showToast(`参数「${p.label}」须为数值`, false);
        return;
      }
      params[p.key] = v;
    }
    try {
      const res = await this.api.saveIndicatorAlgorithm(d.indicator, params).toPromise();
      this.showToast(d.patient_list_implemented
        ? `算法已保存（v${res?.version ?? ''}），已按新条件重新检索`
        : `算法已保存（v${res?.version ?? ''}），该指标清单暂未接通，汇总数不变`);
      await this.loadDetail(d.indicator);
    } catch (e) {
      this.showToast(this.errorDetail(e, '算法保存失败'), false);
    }
  }

  toggleIncluded(id: string, checked: boolean): void {
    this.includedIds.update((set) => {
      const next = new Set(set);
      if (checked) next.add(id); else next.delete(id);
      return next;
    });
  }

  setExcludeReason(id: string, reason: string): void {
    this.excludeReasons.update((m) => ({ ...m, [id]: reason }));
  }

  readonly includedCount = computed(() => {
    const d = this.detail();
    if (!d) return this.includedIds().size;
    return d.patients.filter((pt) => this.includedIds().has(pt.id)).length;
  });

  async confirmDetail(): Promise<void> {
    const d = this.detail();
    const f = this.detailField();
    if (!d || !f) return;
    const included = d.patients.filter((pt) => this.includedIds().has(pt.id)).map((pt) => pt.id);
    const excluded = d.patients
      .filter((pt) => !this.includedIds().has(pt.id))
      .map((pt) => ({ id: pt.id, reason: this.excludeReasons()[pt.id] || '' }));
    if (excluded.some((ex) => !ex.reason.trim())) {
      this.showToast('排除的病人须填写原因', false);
      return;
    }
    try {
      const res = await this.api.confirmIndicator(d.indicator, {
        period: this.period(),
        dept_code: this.deptCode(),
        part: this.detailPart(),
        algorithm_version: d.algorithm.version,
        included,
        excluded,
      }).toPromise();
      const count = res?.count ?? included.length;
      this.values.update((map) => ({
        ...map,
        [f.code]: {
          value: String(count),
          autoFilled: true,
          autoSource: `indicator:${d.indicator}:${this.detailPart()}:confirmed`,
        },
      }));
      this.dirty.set(true);
      this.showToast(`已确认纳入 ${count} 人，记得保存填报`);
      this.closeDetail();
    } catch (e) {
      this.showToast(this.errorDetail(e, '确认纳入失败'), false);
    }
  }

  trackField(_i: number, f: SurveyField): string {
    return f.code;
  }

  trackSection(_i: number, s: SurveySection): string {
    return s.id;
  }

  /** ===== postMessage：与原看板 App.vue 对齐 ===== */

  private notifyHostReady(): void {
    try {
      // 就绪通知不带任何数据；宿主 origin 未知前只能广播类型，上下文回传见 onHostMessage
      window.parent.postMessage({ type: 'SmartCareReady' }, '*');
    } catch {
      /* not embedded */
    }
  }

  private onHostMessage = (e: MessageEvent): void => {
    // 只接受宿主父窗口的消息，任意页面嵌入/弹窗不能改科室上下文
    if (e.source !== window.parent) return;
    const data = e.data as HostMessage | null;
    if (!data || typeof data !== 'object') return;

    if (data.type === 'SmartCareReady') {
      // 宿主就绪 → 只回传给来信的宿主 origin，不广播患者上下文
      if (!e.origin || e.origin === 'null') return;
      try {
        window.parent.postMessage(
          {
            type: 'SmartCare',
            account: null,
            patient: this.hostPatient || {},
            token: null,
          },
          e.origin
        );
      } catch {
        /* ignore */
      }
      return;
    }

    if (data.type === 'SmartCare') {
      const patient = data.patient || {};
      this.hostPatient = patient;
      this.applyDeptFromHost(patient);
    }
  };

  private applyDeptFromHost(patient: SmartCarePatient): void {
    const code = String(patient.deptCode || patient.deptCode2 || '');
    if (!code) return;
    const prev = this.deptCode();
    if (prev === code) return;
    if (!this.confirmLeave()) return;
    this.deptCode.set(code);
    try {
      const u = new URL(window.location.href);
      if (u.searchParams.get('deptCode') !== code) {
        u.searchParams.set('deptCode', code);
        window.history.replaceState({}, '', u);
      }
    } catch {
      /* ignore */
    }
    void this.reloadForDept();
  }

  private applyUrlDept(): void {
    if (this.deptCode() && this.deptCode() !== 'all') return;
    try {
      const fromUrl = new URLSearchParams(window.location.search).get('deptCode');
      if (fromUrl && /^[A-Za-z0-9_-]{1,64}$/.test(fromUrl)) {
        this.deptCode.set(fromUrl);
      }
    } catch {
      /* ignore */
    }
  }

  private bindHostMessage(): void {
    if (this.boundMessage) return;
    window.addEventListener('message', this.onHostMessage);
    this.boundMessage = true;
  }

  private unbindHostMessage(): void {
    if (!this.boundMessage) return;
    window.removeEventListener('message', this.onHostMessage);
    this.boundMessage = false;
  }

  private async boot(): Promise<void> {
    if (this.booted) return;
    this.booted = true;
    const gen = ++this.bootGen;
    try {
      const def = await this.api.getDefinition().toPromise();
      if (gen !== this.bootGen || !def) return;
      this.meta.set({
        formId: def.meta?.formId || 'P01',
        formName: def.meta?.formName || '重症医学专业调查表',
        version: def.meta?.version || 'ncis1',
        source: def.meta?.source || 'NCIS 填报导出',
      });
      this.sections.set(def.sections || []);
      this.fieldIndicators.set(def.field_indicators || {});
      this.loadError.set(false);
      this.initValues(def.sections || []);
    } catch {
      this.loadError.set(true);
      this.showToast('表单加载失败，请重试', false);
      return;
    }
    if (gen !== this.bootGen) return;
    await this.loadFromBackend(gen);
    if (gen !== this.bootGen) return;
    await this.runAutofill(false);
  }

  retryBoot(): void {
    this.booted = false;
    this.loadError.set(false);
    void this.boot();
  }

  private async loadFromBackend(myGen: number): Promise<void> {
    try {
      const res = await this.api.getForm(this.meta().formId, this.deptCode(), this.period()).toPromise();
      if (myGen !== undefined && myGen !== this.bootGen) return;
      if (res && res.db_ready === false) {
        this.showToast('数据库暂不可用，已保存填报未能读出，请勿直接保存覆盖', false);
      }
      if (res?.values) this.applyValues(res.values);
      if (res?.auto_sources) this.applyAutoSources(res.auto_sources);
      if (res?.updated_at) {
        this.lastSavedAt.set(this.formatLocalTime(res.updated_at));
      }
    } catch {
      /* keep blank */
    }
  }

  private async reloadForDept(): Promise<void> {
    this.booted = false;
    this.bootGen += 1;
    const sections = this.sections();
    this.initValues(sections);
    this.lastSavedAt.set('');
    await this.boot();
  }

  private initValues(sections: SurveySection[]): void {
    const map: Record<string, FieldState> = {};
    for (const s of sections) {
      for (const f of s.fields) {
        map[f.code] = { value: '', autoFilled: false, autoSource: '' };
      }
    }
    // S1「你院是否设有重症医学科」不再展示，默认即为「是」
    if (map['P01.S1.I001']) {
      map['P01.S1.I001'] = { value: '是', autoFilled: false, autoSource: '' };
    }
    this.values.set(map);
  }

  private applyValues(data: Record<string, unknown>): void {
    if (!data || typeof data !== 'object') return;
    this.values.update((map) => {
      const next: Record<string, FieldState> = { ...map };
      for (const code of Object.keys(next)) {
        // S1 已隐藏，固定为「是」，不被历史数据覆盖
        if (code === 'P01.S1.I001') continue;
        if (code in data) {
          const raw = data[code];
          next[code] = {
            ...next[code],
            value: raw === null || raw === undefined ? '' : String(raw),
          };
        }
      }
      return next;
    });
  }

  private applyAutoSources(sources: Record<string, string>): void {
    if (!sources || typeof sources !== 'object') return;
    this.values.update((map) => {
      const next: Record<string, FieldState> = { ...map };
      for (const code of Object.keys(next)) {
        if (sources[code]) {
          next[code] = {
            ...next[code],
            autoFilled: true,
            autoSource: sources[code],
          };
        }
      }
      return next;
    });
  }

  private applyAutofill(data: AutofillResponse | undefined, overwrite: boolean): void {
    if (!data?.values) return;
    const numericCodes = new Set<string>();
    for (const s of this.sections()) {
      for (const f of s.fields) {
        if (f.type === '数值') numericCodes.add(f.code);
      }
    }
    const nextValues = data.values;
    const sources = data.sources || {};
    this.values.update((map) => {
      const next: Record<string, FieldState> = { ...map };
      for (const code of Object.keys(next)) {
        // 已确认纳入的人数是人工确认结果，自动填充不得覆盖
        if (next[code].autoSource.endsWith(':confirmed')) continue;
        if (!(code in nextValues)) continue;
        const raw = nextValues[code];
        if (raw === null || raw === undefined || String(raw).trim() === '') continue;
        const value = String(raw);
        const cur = next[code];
        const empty = !this.isFilled(code, next);
        const isAuto = !!cur.autoFilled;
        let invalidNumeric = false;
        if (!empty && numericCodes.has(code)) {
          const s = String(cur.value ?? '').trim();
          invalidNumeric = s !== '' && Number.isNaN(Number(s));
        }
        const canWrite = overwrite || empty || isAuto || invalidNumeric;
        if (!canWrite) continue;
        next[code] = {
          value,
          autoFilled: true,
          autoSource: sources[code] || 'system',
        };
      }
      if (overwrite) {
        for (const code of Object.keys(next)) {
          if (next[code].autoSource.endsWith(':confirmed')) continue;
          if (!(code in nextValues) && next[code].autoFilled) {
            next[code] = { value: '', autoFilled: false, autoSource: '' };
          }
        }
      }
      return next;
    });
  }

  private snapshotValues(): Record<string, string> {
    const map = this.values();
    const out: Record<string, string> = {};
    for (const code of Object.keys(map)) {
      out[code] = map[code].value;
    }
    return out;
  }

  private calcProgress(): ProgressInfo {
    let total = 0;
    let filled = 0;
    let skipped = 0;
    const map = this.values();
    for (const s of this.sections()) {
      for (const f of s.fields) {
        if (f.skip) {
          skipped += 1;
          continue;
        }
        total += 1;
        if (this.isFilled(f.code, map)) filled += 1;
      }
    }
    return {
      total,
      filled,
      skipped,
      percent: total ? Math.round((filled / total) * 100) : 0,
    };
  }

  private defaultPeriod(): string {
    const d = new Date();
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
  }

  /** 后端时间是 UTC 的 ISO 串，显示时转本地时间，不直出原始串 */
  private formatLocalTime(raw: unknown): string {
    const d = raw ? new Date(String(raw)) : new Date();
    if (Number.isNaN(d.getTime())) return '';
    return d.toLocaleString('zh-CN', { hour12: false });
  }

  fieldNote(code: string): string {
    return this.fieldNotes()[code] || '';
  }

  /** 输入框悬停提示只说人话，不露 indicator:ICU-xx:numerator 这类技术标识 */
  autoTitle(code: string): string {
    if (this.autoSource(code).endsWith(':confirmed')) return '已确认纳入人数';
    if (this.isAutoFilled(code)) return '自动填充';
    return this.fieldNote(code);
  }

  /** 后端错误 detail 是人话校验信息，直接展示；无 detail 时用兜底文案 */
  private errorDetail(e: unknown, fallback: string): string {
    const detail = (e as { error?: { detail?: unknown } })?.error?.detail;
    return typeof detail === 'string' && detail ? detail : fallback;
  }

  private showToast(msg: string, ok = true): void {
    this.toastMsg.set(msg);
    this.toastOk.set(ok);
    if (this.toastTimer) clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(() => this.toastMsg.set(''), 2000);
  }

  private onScroll = (): void => {
    let current = this.mainSections()[0]?.id || 'S2';
    for (const s of this.mainSections()) {
      const el = document.getElementById(`survey-${s.id}`);
      if (!el) continue;
      const top = el.getBoundingClientRect().top;
      if (top <= 120) current = s.id;
    }
    if (current) this.activeSection.set(current);
  };

  private bindWindowEvents(): void {
    if (!this.boundScroll) {
      window.addEventListener('scroll', this.onScroll, { passive: true });
      this.boundScroll = true;
    }
  }

  private unbindWindowEvents(): void {
    if (this.boundScroll) {
      window.removeEventListener('scroll', this.onScroll);
      this.boundScroll = false;
    }
  }
}
