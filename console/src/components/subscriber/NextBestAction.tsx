import React from 'react';
import { api } from '../../api/client';
import { useToast } from '../../context/ToastContext';

interface NextBestActionProps {
  recommendation?: {
    id: string;
    title: string;
    reason: string[];
    actions: { id: string; label: string }[];
  };
}

export const NextBestAction: React.FC<NextBestActionProps> = ({ recommendation }) => {
  const { addToast } = useToast();

  if (!recommendation) {
    return (
      <div className="panel" style={{ padding: 20, color: 'var(--mut)', fontSize: 13 }}>
        No pending recommendations for this subscriber.
      </div>
    );
  }

  const handleAction = (actionLabel: string) => {
    addToast({
      type: 'success',
      title: 'Action Triggered',
      message: `Executed: "${actionLabel}". Audit log entry recorded.`
    });
  };

  return (
    <div
      style={{
        padding: '18px 20px',
        borderRadius: 14,
        background: 'linear-gradient(180deg, var(--accw), transparent 70%), var(--s1)',
        border: '1px solid color-mix(in srgb, var(--acc) 35%, transparent)'
      }}
    >
      <span className="chip acc">
        <i />
        Next best action
      </span>
      <h2 style={{ fontSize: 16, margin: '8px 0 6px', color: 'var(--fg)' }}>
        {recommendation.title}
      </h2>
      <p style={{ margin: '0 0 14px', color: 'var(--fg2)', fontSize: 13.5, maxWidth: '54ch' }}>
        Identified optimization for subscriber based on observed signalling and catalog capability.
      </p>

      <ul style={{ display: 'grid', gap: 6, margin: '0 0 16px', padding: 0, listStyle: 'none' }}>
        {recommendation.reason.map((r, i) => (
          <li key={i} style={{ display: 'flex', gap: 8, fontSize: 13, color: 'var(--fg2)' }}>
            <svg
              style={{ flex: 'none', width: 15, height: 15, marginTop: 2, stroke: 'var(--ok)', fill: 'none', strokeWidth: 2 }}
              viewBox="0 0 24 24"
            >
              <path d="M5 12.5l4.5 4.5L19 7.5" />
            </svg>
            <span>{r}</span>
          </li>
        ))}
      </ul>

      <div className="row">
        {api.isMock && recommendation.actions.map((act, idx) => (
          <button
            key={act.id}
            className={`btn ${idx === 0 ? 'pri' : ''}`}
            onClick={() => handleAction(act.label)}
          >
            {act.label}
          </button>
        ))}
      </div>
    </div>
  );
};
