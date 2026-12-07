import React from 'react';
import { Evidence } from '../../types/contracts';
import { EvidenceBadge } from '../common/Badge';

interface SourceItem {
  fact: string;
  value: string;
  source: string;
  evidence: Evidence;
}

interface SourcesTableProps {
  sources?: SourceItem[];
}

export const SourcesTable: React.FC<SourcesTableProps> = ({ sources = [] }) => {
  return (
    <div className="panel tbl">
      <table className="src-table">
        <thead>
          <tr>
            <th style={{ width: '22%' }}>Fact</th>
            <th style={{ width: '38%' }}>Value</th>
            <th style={{ width: '22%' }}>Source</th>
            <th style={{ width: '18%' }}>Evidence</th>
          </tr>
        </thead>
        <tbody>
          {sources.map((s, idx) => (
            <tr key={idx}>
              <td style={{ fontWeight: 500, color: 'var(--fg)' }}>{s.fact}</td>
              <td style={{ color: 'var(--fg2)' }}>{s.value}</td>
              <td style={{ color: 'var(--mut)', fontSize: 12.5 }}>{s.source}</td>
              <td>
                <EvidenceBadge evidence={s.evidence} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
};
