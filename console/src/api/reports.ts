// Reports API (Device Intelligence via the Control Center gateway).
const API_BASE = import.meta.env.VITE_API_BASE || '/api/v1';

export interface ReportParam { key: string; label: string; type: string; defaultValue: unknown }
export interface ReportColumn { key: string; label: string; format: 'text' | 'number' | 'count' | 'percent' | 'time' | 'decimal' }
export interface ReportChart { type: 'bar' | 'line' | 'stacked' | 'none'; x: string | null; y: string[] }
export interface ReportDef {
  id: string; title: string; category: string; description: string; audience: string; params: ReportParam[];
  columns?: ReportColumn[]; chart?: ReportChart; dimensions?: string[]; measures?: Record<string, string>;
}
export interface ReportResult {
  runId: string; reportId: string; title: string; description?: string; columns: ReportColumn[]; rows: Record<string, unknown>[];
  chart: ReportChart; summary: Record<string, number>; generatedAt: string; tookMs: number;
}
export interface ReportRun { id: string; reportId: string; scheduleId?: string; status: string; startedAt: string; finishedAt?: string; rowCount?: number; error?: string; requestedBy?: string }
export interface ReportSchedule { id: string; reportId: string; name: string; every: string; atHour: number; webhookUrl?: string; enabled: boolean; nextRun: string; lastRun?: string }

const token = () => localStorage.getItem('devicelens_token') || '';
const h = (json = false): HeadersInit => ({ Authorization: `Bearer ${token()}`, ...(json ? { 'Content-Type': 'application/json' } : {}) });

export const reportsApi = {
  async catalog(): Promise<ReportDef[]> { return (await fetch(`${API_BASE}/reports`, { headers: h() })).json(); },
  async run(id: string, body: unknown): Promise<ReportResult> {
    const r = await fetch(`${API_BASE}/reports/${id}/run`, { method: 'POST', headers: h(true), body: JSON.stringify(body) });
    return r.json();
  },
  async runs(): Promise<ReportRun[]> { return (await fetch(`${API_BASE}/reports/runs?limit=30`, { headers: h() })).json(); },
  async result(runId: string): Promise<ReportResult> { return (await fetch(`${API_BASE}/reports/runs/${runId}`, { headers: h() })).json(); },
  async schedules(): Promise<ReportSchedule[]> { return (await fetch(`${API_BASE}/reports/schedules`, { headers: h() })).json(); },
  async schedule(body: unknown): Promise<{ id: string }> {
    return (await fetch(`${API_BASE}/reports/schedules`, { method: 'POST', headers: h(true), body: JSON.stringify(body) })).json();
  },
  async unschedule(id: string): Promise<void> { await fetch(`${API_BASE}/reports/schedules/${id}`, { method: 'DELETE', headers: h() }); },
  /** Downloads CSV or opens the printable document (authenticated fetch → blob). */
  async open(runId: string, format: 'csv' | 'html', name: string) {
    const r = await fetch(`${API_BASE}/reports/runs/${runId}?format=${format}`, { headers: h() });
    const blob = await r.blob();
    const url = URL.createObjectURL(blob);
    if (format === 'html') { window.open(url, '_blank'); return; }
    const a = document.createElement('a');
    a.href = url; a.download = `${name}.csv`; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 5000);
  }
};
