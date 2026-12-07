import React, { useState, useEffect } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { Segment, SegmentPreview } from '../../types/contracts';
import { PageHeader } from '../../components/layout/PageHeader';
import { Pager } from '../../components/common/Pager';
import { Modal } from '../../components/common/Modal';
import { useToast } from '../../context/ToastContext';

/** Plain-language chips for a stored segment filter. */
function describeFilter(f: Record<string, any>): string[] {
  const out: string[] = [];
  const CAP: Record<string, string> = { nr: '5G', ourNr: '5G on our bands', lte: '4G', volte: 'VoLTE', vonr: 'VoNR', vowifi: 'VoWiFi', esim: 'eSIM' };
  const RAT: Record<string, string> = { NR: '5G', EUTRAN: '4G', UTRAN: '3G', GERAN: '2G' };
  if (f.brands?.length) out.push(f.brands.join(', '));
  if (f.deviceTypes?.length) out.push(f.deviceTypes.map((t: string) => t.toLowerCase().replace('_', ' ')).join(', '));
  if (f.os?.length) out.push(f.os.join(', '));
  Object.entries(f.capabilities || {}).forEach(([k, v]) => out.push(`${v ? '' : 'no '}${CAP[k] || k}`));
  Object.entries(f.ratUsed || {}).forEach(([k, v]) => out.push(`${v ? 'uses' : 'not on'} ${RAT[k] || k}`));
  if (f.releaseYearMax) out.push(`released ≤ ${f.releaseYearMax}`);
  if (f.releaseYearMin) out.push(`released ≥ ${f.releaseYearMin}`);
  if (f.roaming !== undefined) out.push(f.roaming ? 'roaming' : 'home network');
  if (f.iot !== undefined) out.push(f.iot ? 'IoT SIM' : 'consumer SIM');
  if (f.eventWithinDays) out.push(`${String(f.eventWithinDays.subkind || f.eventWithinDays.type).toLowerCase().replace(/_/g, ' ')} in ${f.eventWithinDays.days} d`);
  if (f.areas?.length) out.push(`${f.areas.length} area${f.areas.length > 1 ? 's' : ''}`);
  if (f.allActive) out.push('all active subscribers');
  return out;
}

export const SegmentsPage: React.FC = () => {
  const location = useLocation();
  const navigate = useNavigate();
  const { addToast } = useToast();

  const [segments, setSegments] = useState<Segment[]>([]);
  const [base, setBase] = useState(0);
  const [segPage, setSegPage] = useState(0);
  useEffect(() => { api.getOverview().then(o => setBase(o.subscribers || 0)).catch(() => undefined); }, []);
  const [loading, setLoading] = useState(true);
  const [createOpen, setCreateOpen] = useState(false);

  // Filter builder form state
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [selectedBrand, setSelectedBrand] = useState('ALL');
  const [selectedType, setSelectedType] = useState('ALL');
  const [selectedNrCapable, setSelectedNrCapable] = useState(false);
  const [selectedVolteCapable, setSelectedVolteCapable] = useState(false);
  const [selectedEsimCapable, setSelectedEsimCapable] = useState(false);
  const [selectedEventWithin, setSelectedEventWithin] = useState('NONE');
  const [ourBandsOnly, setOurBandsOnly] = useState(false);
  const [notOnNr, setNotOnNr] = useState(false);
  const [brands, setBrands] = useState<string[]>(['Samsung', 'Tecno', 'Apple', 'Infinix', 'itel', 'Xiaomi']);

  // Brands from the live base; ?brand=&type= presets from a subscriber or device page.
  useEffect(() => {
    if (!api.isMock) {
      api.getLandscape().then(l => setBrands(Object.keys(l.byBrand || {}).filter(b => b && b !== 'Unknown'))).catch(() => undefined);
    }
    const q = new URLSearchParams(location.search);
    if (q.get('brand')) { setSelectedBrand(q.get('brand') as string); setCreateOpen(true); setName(`${q.get('brand')} owners`); }
    if (q.get('type')) setSelectedType(q.get('type') as string);
  }, [location.search]);

  /** One filter for both preview and save (backend contract via the adapter). */
  const buildFilter = () => {
    const ev: Record<string, { eventType: string; days: number }> = {
      DEV_CHANGE_7: { eventType: 'DEVICE_CHANGE', days: 7 }, DEV_CHANGE_30: { eventType: 'DEVICE_CHANGE', days: 30 },
      NEW_SUB_14: { eventType: 'NEW_SUBSCRIBER', days: 14 }, SIM_SWAP_30: { eventType: 'SIM_SWAP', days: 30 }
    };
    return {
      brand: selectedBrand !== 'ALL' ? [selectedBrand] : undefined,
      deviceType: selectedType !== 'ALL' ? [selectedType] : undefined,
      ratCapable: selectedNrCapable ? (['NR'] as ('NR')[]) : undefined,
      capabilities: [
        ...(selectedVolteCapable ? ['VoLTE'] : []),
        ...(selectedEsimCapable ? ['eSIM'] : []),
        ...(ourBandsOnly ? ['5G_OUR_BANDS'] : [])
      ],
      eventsWithinDays: ev[selectedEventWithin],
      notOnNr
    };
  };

  // Preview state
  const [preview, setPreview] = useState<SegmentPreview | null>(null);
  const [previewing, setPreviewing] = useState(false);

  useEffect(() => {
    loadSegments();
    // Check if navigated from a Readiness Gap
    const state = location.state as { gapName?: string; filterModel?: string; filterBrand?: string } | undefined;
    if (state?.gapName) {
      setName(`Segment: ${state.gapName}`);
      setDescription(`Targeted group automatically generated from network readiness gap analysis.`);
      if (state.gapName.includes("5G")) setSelectedNrCapable(true);
      if (state.gapName.includes("VoLTE")) setSelectedVolteCapable(true);
      if (state.gapName.includes("eSIM")) setSelectedEsimCapable(true);
      setCreateOpen(true);
    }
  }, [location.state]);

  const loadSegments = async () => {
    try {
      setLoading(true);
      const res = await api.getSegments();
      setSegments(res);
    } finally {
      setLoading(false);
    }
  };

  const handleRunPreview = async () => {
    try {
      setPreviewing(true);
      const res = await api.previewSegment(buildFilter());
      setPreview(res);
    } finally {
      setPreviewing(false);
    }
  };

  const handleSaveSegment = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!name.trim()) return;
    try {
      const created = await api.createSegment({
        name: name.trim(),
        description: description.trim() || 'Custom audience segment filter',
        filter: buildFilter()
      });
      setSegments(prev => [created, ...prev]);
      setCreateOpen(false);
      setName('');
      setDescription('');
      setPreview(null);
      addToast({
        type: 'success',
        title: 'Segment Created',
        message: `Saved "${created.name}" with live count preview.`
      });
    } catch {
      addToast({ type: 'error', title: 'Failed to create segment' });
    }
  };

  return (
    <div>
      <PageHeader
        breadcrumbs={[{ label: "Engage" }, { label: "Segments" }]}
        title="Segments"
        subtitle="Audiences built from device capabilities, network use and recent events. Each one is counted when saved and re-resolved when a campaign starts."
        badges={<span className="chip"><i />{segments.length} segments</span>}
        actions={
          <button className="btn pri" onClick={() => setCreateOpen(true)}>
            Build New Segment
          </button>
        }
      />

      {/* Saved Segments List */}
      <div className="sec">
        <div className="g g-3" style={{ marginTop: 18 }}>
          {segments.slice(segPage * 12, (segPage + 1) * 12).map(seg => (
            <div key={seg.id} className="panel" style={{ padding: '18px 20px', display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', gap: 10 }}>
                <div style={{ fontWeight: 620, fontSize: 15, color: 'var(--fg)', letterSpacing: '-0.01em' }}>{seg.name}</div>
                <span style={{ fontSize: 11, color: 'var(--faint)', whiteSpace: 'nowrap' }}>counted {new Date(seg.updatedAt).toLocaleDateString([], { day: 'numeric', month: 'short' })}</span>
              </div>
              <div style={{ display: 'flex', alignItems: 'baseline', gap: 8 }}>
                <span className="metric" style={{ fontSize: 28 }}>{seg.count.toLocaleString()}</span>
                <span style={{ fontSize: 12, color: 'var(--mut)' }}>subscribers{base ? ` · ${((100 * seg.count) / base).toFixed(1)}% of the base` : ''}</span>
              </div>
              {base > 0 && <div style={{ height: 5, borderRadius: 3, background: 'var(--s3)' }}><div style={{ width: `${Math.min(100, (100 * seg.count) / base)}%`, height: '100%', borderRadius: 3, background: 'var(--c1)' }} /></div>}
              {seg.description && <p style={{ fontSize: 12.5, color: 'var(--mut)', margin: 0, lineHeight: 1.45 }}>{seg.description}</p>}
              <div style={{ display: 'flex', gap: 5, flexWrap: 'wrap' }}>
                {describeFilter(seg.rawFilter || {}).map(t => <span key={t} className="chip sm">{t}</span>)}
              </div>
              <div style={{ display: 'flex', gap: 8, marginTop: 'auto', paddingTop: 4 }}>
                <button className="btn sm" style={{ flex: 1 }}
                  onClick={() => (api.isMock ? addToast({ type: 'info', title: 'Attached to Campaign', message: `Selected ${seg.name} as target.` }) : navigate('/engage/campaigns', { state: { segmentId: seg.id } }))}>
                  Create campaign
                </button>
              </div>
            </div>
          ))}
        </div>
        <Pager page={segPage} size={12} total={segments.length} onPage={setSegPage} />
      </div>

      {/* Segment Builder Dialog */}
      <Modal
        open={createOpen}
        onOpenChange={setCreateOpen}
        title="Audience Segment Builder"
        description="Filter subscribers by hardware specifications, observed network behaviors and event timelines."
        maxWidth={640}
      >
        <form onSubmit={handleSaveSegment} style={{ display: 'grid', gap: 14 }}>
          <div className="form-group">
            <label>Segment Name</label>
            <input
              className="input-text"
              required
              placeholder="Segment name"
              value={name}
              onChange={e => setName(e.target.value)}
            />
          </div>

          <div className="form-group">
            <label>Description</label>
            <input
              className="input-text"
              placeholder="Targeting rationale and criteria"
              value={description}
              onChange={e => setDescription(e.target.value)}
            />
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
            <div className="form-group">
              <label>Device Brand</label>
              <select
                className="input-select"
                value={selectedBrand}
                onChange={e => setSelectedBrand(e.target.value)}
              >
                <option value="ALL">All Brands</option>
                {brands.map(b => <option key={b} value={b}>{b}</option>)}
              </select>
            </div>

            <div className="form-group">
              <label>Device Type</label>
              <select
                className="input-select"
                value={selectedType}
                onChange={e => setSelectedType(e.target.value)}
              >
                <option value="ALL">All Device Types</option>
                <option value="SMARTPHONE">Smartphone</option>
                <option value="FEATURE_PHONE">Feature phone</option>
                <option value="TABLET">Tablet</option>
                <option value="ROUTER">Router / CPE</option>
                <option value="MODEM">Modem / dongle</option>
                <option value="IOT_MODULE">IoT module</option>
                <option value="WEARABLE">Wearable</option>
              </select>
            </div>
          </div>

          <div className="form-group">
            <label>Hardware Capabilities Required</label>
            <div style={{ display: 'flex', gap: 16, marginTop: 4 }}>
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
                <input
                  type="checkbox"
                  checked={selectedNrCapable}
                  onChange={e => setSelectedNrCapable(e.target.checked)}
                />
                5G NR
              </label>
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
                <input type="checkbox" checked={ourBandsOnly} onChange={e => setOurBandsOnly(e.target.checked)} />
                On our 5G bands
              </label>
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
                <input type="checkbox" checked={notOnNr} onChange={e => setNotOnNr(e.target.checked)} />
                Not using 5G (30 days)
              </label>
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
                <input
                  type="checkbox"
                  checked={selectedVolteCapable}
                  onChange={e => setSelectedVolteCapable(e.target.checked)}
                />
                VoLTE HD Voice
              </label>
              <label style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 13 }}>
                <input
                  type="checkbox"
                  checked={selectedEsimCapable}
                  onChange={e => setSelectedEsimCapable(e.target.checked)}
                />
                Consumer eSIM
              </label>
            </div>
          </div>

          <div className="form-group">
            <label>Observed Signalling Events</label>
            <select
              className="input-select"
              value={selectedEventWithin}
              onChange={e => setSelectedEventWithin(e.target.value)}
            >
              <option value="NONE">Any / No event restriction</option>
              <option value="DEV_CHANGE_7">DEVICE_CHANGE within last 7 days</option>
              <option value="DEV_CHANGE_30">DEVICE_CHANGE within last 30 days</option>
              <option value="NEW_SUB_14">NEW_SUBSCRIBER within last 14 days</option>
              <option value="SIM_SWAP_30">SIM_SWAP within last 30 days</option>
            </select>
          </div>

          {/* Live Preview Button & Card */}
          <div style={{ marginTop: 4 }}>
            <button
              type="button"
              className="btn"
              onClick={handleRunPreview}
              disabled={previewing}
              style={{ width: '100%', marginBottom: 12 }}
            >
              {previewing ? 'Evaluating Criteria Over Hot State...' : 'Compute Live Reach Preview'}
            </button>

            {preview && (
              <div style={{ background: 'var(--s2)', borderRadius: 9, padding: '14px 16px', border: '1px solid var(--line2)' }}>
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 12, textAlign: 'center' }}>
                  <div>
                    <span className="eyebrow">Matching Total</span>
                    <div className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--fg)', marginTop: 2 }}>
                      {preview.count.toLocaleString()}
                    </div>
                  </div>
                  <div>
                    <span className="eyebrow">SMS Reachable</span>
                    <div className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--ok)', marginTop: 2 }}>
                      {preview.reachable.toLocaleString()}
                    </div>
                    <span style={{ fontSize: 10, color: 'var(--mut)' }}>after opt-outs &amp; DND</span>
                  </div>
                  <div>
                    <span className="eyebrow">OTA-Capable</span>
                    <div className="mono" style={{ fontSize: 18, fontWeight: 700, color: 'var(--acc2)', marginTop: 2 }}>
                      {preview.otaCapable.toLocaleString()}
                    </div>
                    <span style={{ fontSize: 10, color: 'var(--mut)' }}>OMA-CP compatible</span>
                  </div>
                </div>
              </div>
            )}
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 12 }}>
            <button type="button" className="btn" onClick={() => setCreateOpen(false)}>Cancel</button>
            <button type="submit" className="btn pri">Save Cohort</button>
          </div>
        </form>
      </Modal>
    </div>
  );
};
