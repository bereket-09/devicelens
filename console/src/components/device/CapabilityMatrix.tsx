import React from 'react';
import { DeviceSummary, Evidence } from '../../types/contracts';
import { api } from '../../api/client';
import { EvidenceBadge } from '../common/Badge';

interface CapabilityMatrixProps {
  device: DeviceSummary;
}

export const CapabilityMatrix: React.FC<CapabilityMatrixProps> = ({ device }) => {
  const caps = device.caps;

  const rows: { category: string; items: { name: string; active: boolean; evidence: Evidence }[] }[] = [
    {
      category: "Radio",
      items: [
        { name: "GSM (2G)", active: !!caps.gsm.value, evidence: caps.gsm.evidence },
        { name: "UMTS (3G)", active: !!caps.umts.value, evidence: caps.umts.evidence },
        { name: "LTE (4G)", active: !!caps.lte.value, evidence: caps.lte.evidence },
        { name: "5G NR", active: !!caps.nr.value, evidence: caps.nr.evidence }
      ]
    },
    {
      category: "Voice",
      items: [
        { name: "VoLTE", active: !!caps.volte.value, evidence: caps.volte.evidence },
        { name: "VoNR", active: !!caps.vonr.value, evidence: caps.vonr.evidence },
        { name: "VoWiFi", active: !!caps.vowifi.value, evidence: caps.vowifi.evidence }
      ]
    },
    {
      category: "Wireless",
      items: [
        ...(api.isMock || caps.wifi ? [{ name: caps.wifi || "Wi-Fi 5 (ac)", active: true, evidence: "confirmed" as const }] : []),
        ...(api.isMock ? [{ name: "Bluetooth 5.3", active: true, evidence: "confirmed" as const }] : []),
        { name: "NFC", active: !!caps.nfc.value, evidence: caps.nfc.evidence }
      ]
    },
    {
      category: "SIM",
      items: [
        { name: caps.dualSim.value ? "Dual Nano-SIM" : "Single SIM", active: true, evidence: caps.dualSim.evidence },
        { name: "eSIM", active: !!caps.esim.value, evidence: caps.esim.evidence }
      ]
    },
    ...(api.isMock ? [{
      category: "Positioning",
      items: [
        { name: "GPS", active: true, evidence: "confirmed" as const },
        { name: "GLONASS", active: true, evidence: "confirmed" as const },
        { name: "Galileo", active: true, evidence: "confirmed" as const },
        { name: "BeiDou", active: true, evidence: "confirmed" as const }
      ]
    }] : [])
  ];

  return (
    <div className="panel" style={{ padding: '16px 20px' }}>
      <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 13.5 }}>
        <tbody>
          {rows.map((row, idx) => (
            <tr key={row.category} style={{ borderBottom: idx < rows.length - 1 ? '1px solid var(--line)' : 0 }}>
              <td
                style={{
                  padding: '12px 6px',
                  color: 'var(--faint)',
                  font: '500 11px var(--m)',
                  letterSpacing: '0.1em',
                  textTransform: 'uppercase',
                  width: 120,
                  verticalAlign: 'middle'
                }}
              >
                {row.category}
              </td>
              <td style={{ padding: '12px 6px' }}>
                <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
                  {row.items.map(item => (
                    <EvidenceBadge
                      key={item.name}
                      evidence={item.active ? item.evidence : 'unknown'}
                      label={`${item.name}${!item.active ? ' (Unsupported)' : ''}`}
                    />
                  ))}
                </div>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
};
