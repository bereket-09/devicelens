import React from 'react';
import { Link } from 'react-router-dom';
import { DeviceSummary, Rat, Valued } from '../../types/contracts';

interface DeviceStageProps {
  device?: DeviceSummary;
  ratMix?: Partial<Record<Rat, number>>;
  deviceSince?: string;
}

type Cell = { label: string; state: string; cls: string; color: string };

/** Capability as the network sees it: observed in use, capable but unused, not supported, or unknown. */
function cap(label: string, v: Valued<boolean> | undefined, usedDays?: number): Cell {
  if (usedDays !== undefined && usedDays > 0) return { label, state: 'OBSERVED', cls: 'c-obs', color: 'var(--acc2)' };
  if (v?.value === true) return usedDays !== undefined
    ? { label, state: 'CAPABLE · UNUSED', cls: 'c-gap', color: 'var(--warn)' }
    : { label, state: (v.evidence || 'spec').toUpperCase(), cls: 'c-conf', color: 'var(--ok)' };
  if (v?.value === false) return { label, state: 'NOT SUPPORTED', cls: 'c-no', color: 'var(--faint)' };
  return { label, state: 'UNKNOWN', cls: '', color: 'var(--faint)' };
}

const since = (iso?: string) => {
  if (!iso) return null;
  const d = Math.max(0, Math.round((Date.now() - new Date(iso).getTime()) / 86400000));
  return d === 0 ? 'today' : d === 1 ? 'yesterday' : `${d} days ago`;
};

export const DeviceStage: React.FC<DeviceStageProps> = ({ device, ratMix, deviceSince }) => {
  if (!device) {
    return (
      <div className="panel" style={{ padding: 24, textAlign: 'center', color: 'var(--mut)' }}>
        No device identified yet for this subscriber. It appears with the first IMEI from S6a, MAP, Gy or a feed.
      </div>
    );
  }
  const name = device.name && device.brand && device.name.toLowerCase().startsWith(device.brand.toLowerCase()) ? device.name : [device.brand, device.name].filter(Boolean).join(' ');
  const c = device.caps;
  const cells: Cell[] = [
    cap('2G', c.gsm, ratMix?.GERAN),
    cap('3G', c.umts, ratMix?.UTRAN),
    cap('LTE', c.lte, ratMix?.EUTRAN),
    cap('5G NR', c.nr, ratMix?.NR),
    cap('VoLTE', c.volte),
    cap('VoNR', c.vonr),
    cap('VoWiFi', c.vowifi),
    cap('eSIM', c.esim),
    cap('NFC', c.nfc),
    cap('Dual SIM', c.dualSim)
  ];
  if (device.supportsOurNr === true) {
    const overlap = (device.nrBands || []).filter(b => (device.ourNrBands || []).includes(b));
    const ours = overlap.join(' ');
    cells.splice(4, 0, { label: 'Our 5G bands', state: ours ? `SUPPORTED · ${ours.split(' ').slice(0, 3).join(' ')}` : 'SUPPORTED', cls: 'c-conf', color: 'var(--ok)' });
  } else if (device.supportsOurNr === false) {
    cells.splice(4, 0, { label: 'Our 5G bands', state: 'NOT SUPPORTED', cls: 'c-no', color: 'var(--faint)' });
  }
  const now = new Date();

  return (
    <div className="panel" style={{ display: 'grid', gridTemplateColumns: 'minmax(200px, 240px) minmax(0, 1fr)', overflow: 'hidden' }}>
      <div style={{ position: 'relative', display: 'grid', placeItems: 'center', padding: '24px 0', background: 'radial-gradient(120% 90% at 50% 18%, var(--stage1), var(--stage2))',
        borderRight: '1px solid var(--line)', minHeight: 320 }}>
        {device.imageUrl ? (
          <img src={device.imageUrl} alt={name} style={{ maxWidth: '78%', maxHeight: 260, objectFit: 'contain', filter: 'drop-shadow(0 18px 22px rgba(0,0,0,.45))' }} />
        ) : (
          <div style={{ position: 'relative', width: 'min(150px, 70%)', aspectRatio: '9 / 19', borderRadius: 24, background: '#12161f', border: '3px solid #2a313d',
            boxShadow: '0 24px 30px rgba(0,0,0,0.5)', padding: 4, display: 'flex' }} aria-label="Generic handset">
            <div style={{ flex: 1, borderRadius: 18, position: 'relative', background: 'linear-gradient(160deg, #2c4b6e, #162238 60%, #0f1626)' }}>
              <div style={{ position: 'absolute', top: '24%', left: 0, right: 0, textAlign: 'center', color: '#f2f6ff', fontWeight: 300, fontSize: 22 }}>
                {now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</div>
              <div style={{ position: 'absolute', top: 'calc(24% + 28px)', left: 0, right: 0, textAlign: 'center', color: '#dbe5ffcc', fontSize: 10 }}>
                {now.toLocaleDateString([], { weekday: 'short', day: 'numeric', month: 'short' })}</div>
            </div>
          </div>
        )}
        <div style={{ position: 'absolute', left: 10, bottom: 8, right: 10, fontSize: 10, color: 'var(--faint)', textAlign: 'center' }}>
          {device.imageUrl ? 'Catalog image' : 'No image in catalog'} · TAC {device.tac}
        </div>
      </div>

      <div style={{ padding: '20px 24px', minWidth: 0 }}>
        <div className="eyebrow">Current device{deviceSince ? ` · since ${since(deviceSince)}` : ''}</div>
        <h2 style={{ fontSize: 20, marginTop: 4, color: 'var(--fg)' }}>{name || `TAC ${device.tac}`}</h2>
        <div className="sub" style={{ marginTop: 2 }}>
          {[device.deviceType?.replace('_', ' ').toLowerCase(), device.os, device.releaseYear ? `released ${device.releaseYear}` : null, device.modelCode].filter(Boolean).join(' · ') || `TAC ${device.tac}`}
        </div>

        {device.highlights && device.highlights.length > 0 && (
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(110px, 1fr))', margin: '16px 0 14px', borderTop: '1px solid var(--line)',
            borderBottom: '1px solid var(--line)', padding: '12px 0' }}>
            {device.highlights.slice(0, 4).map((h, i) => (
              <div key={h.label} style={{ padding: '0 10px', borderLeft: i ? '1px solid var(--line)' : 'none', minWidth: 0 }}>
                <b style={{ display: 'block', fontSize: 14, fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }} title={h.value}>{h.value}</b>
                <span style={{ fontSize: 11, color: 'var(--mut)' }}>{h.sub || h.label}</span>
              </div>
            ))}
          </div>
        )}

        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(112px, 1fr))', gap: 6, marginTop: 12 }} aria-label="Capabilities">
          {cells.map(x => (
            <div key={x.label} className={`cell ${x.cls}`}>
              <b style={{ display: 'block', fontSize: 12.5, fontWeight: 600 }}>{x.label}</b>
              <small style={{ font: '500 10px var(--m)', color: x.color }}>{x.state}</small>
            </div>
          ))}
          {c.wifi && (
            <div className="cell"><b style={{ display: 'block', fontSize: 12.5, fontWeight: 600 }}>{c.wifi}</b>
              <small style={{ font: '500 10px var(--m)', color: 'var(--faint)' }}>SPEC</small></div>
          )}
        </div>
        <div style={{ fontSize: 11, color: 'var(--faint)', marginTop: 8 }}>
          Observed = seen on that radio in the last 30 days. Capability evidence: {c.lte?.evidence || 'unknown'} (GSMA import makes it confirmed).
        </div>
        <div style={{ marginTop: 16 }}>
          <Link className="btn" to={device.modelId ? `/operate/devices/models/${encodeURIComponent(device.modelId)}` : `/operate/devices/tac/${device.tac}`}>
            Open device page
          </Link>
        </div>
      </div>
    </div>
  );
};
