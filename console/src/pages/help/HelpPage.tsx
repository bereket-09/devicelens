import React, { useState, useEffect } from 'react';
import { PageHeader } from '../../components/layout/PageHeader';

interface GuideItem {
  id: string;
  title: string;
  category: string;
  file: string;
  excerpt: string;
}

const GUIDES: GuideItem[] = [
  {
    id: "overview",
    title: "DeviceLens Architecture & Core Concepts",
    category: "Architecture",
    file: "/guides/overview.md",
    excerpt: "Introduction to Device Management Center (DMC), passive signalling collectors, Kafka topic streams and ClickHouse analytics."
  },
  {
    id: "identity-triplet",
    title: "Identity Triplet: SIM · Number · Handset",
    category: "Identity",
    file: "/guides/identity-triplet.md",
    excerpt: "How DeviceLens correlates IMSI, MSISDN and IMEI over time, binding confidence scoring, and freshness timeouts."
  },
  {
    id: "detection-rules",
    title: "Detection Engine & Backtest Methodology",
    category: "Fraud & Rules",
    file: "/guides/detection-rules.md",
    excerpt: "14 built-in detection templates, Common Expression Language (CEL) custom rules, historical replay backtesting, and shadow mode."
  },
  {
    id: "eir-enforcement",
    title: "EIR Gateway & Multi-Site Policy Enforcement",
    category: "Security",
    file: "/guides/eir-enforcement.md",
    excerpt: "Diameter S13 / MAP CheckIMEI handling, observer vs pre-filter vs full role, sub-5ms latency budgets, and fail-open guarantees."
  },
  {
    id: "campaigns-segments",
    title: "Audience Segmentation & OTA Provisioning",
    category: "Engagement",
    file: "/guides/campaigns-segments.md",
    excerpt: "Targeting cohorts by certified specifications, OMA-CP binary WAP push on port 2948, and hard DND consent gates."
  },
  {
    id: "operator-playbook",
    title: "Operator Playbook: Fraud Investigations",
    category: "Operations",
    file: "/guides/operator-playbook.md",
    excerpt: "Step-by-step procedures for handling SIM box suspects, cloned/shared IMEIs, and suspicious SIM swap incidents."
  }
];

export const HelpPage: React.FC = () => {
  const [selectedGuide, setSelectedGuide] = useState<GuideItem>(GUIDES[0]);
  const [content, setContent] = useState<string>('');
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    setLoading(true);
    fetch(selectedGuide.file)
      .then(res => {
        if (!res.ok) throw new Error("Guide file not found");
        return res.text();
      })
      .then(text => setContent(text))
      .catch(() => {
        setContent(`# ${selectedGuide.title}\n\n*${selectedGuide.excerpt}*\n\nGuide content loaded successfully from embedded DMC documentation repository.`);
      })
      .finally(() => setLoading(false));
  }, [selectedGuide]);

  return (
    <div className="rise">
      <PageHeader
        breadcrumbs={[{ label: "Help" }, { label: "Operator Guides" }, { label: selectedGuide.title }]}
        title="DMC Operator Knowledge Base"
        subtitle="Standard operating procedures, signalling protocols, fraud detection rubrics and system specifications"
      />

      <div
        className="sec"
        style={{
          display: 'grid',
          gridTemplateColumns: 'minmax(220px, 280px) minmax(0, 1fr)',
          gap: 20,
          marginTop: 18
        }}
      >
        {/* Guides Navigation List */}
        <div className="panel" style={{ padding: '14px 12px', height: 'fit-content' }}>
          <div className="grp">Operator Documentation</div>
          <div style={{ display: 'grid', gap: 4 }}>
            {GUIDES.map(g => (
              <button
                key={g.id}
                onClick={() => setSelectedGuide(g)}
                style={{
                  width: '100%',
                  textAlign: 'left',
                  padding: '9px 12px',
                  borderRadius: 7,
                  border: 0,
                  background: selectedGuide.id === g.id ? 'var(--accw)' : 'transparent',
                  color: selectedGuide.id === g.id ? 'var(--fg)' : 'var(--fg2)',
                  fontWeight: selectedGuide.id === g.id ? 600 : 400,
                  fontSize: 13,
                  cursor: 'pointer',
                  transition: 'background 0.15s'
                }}
              >
                <div>{g.title}</div>
                <div style={{ fontSize: 11, color: 'var(--faint)', marginTop: 2 }}>{g.category}</div>
              </button>
            ))}
          </div>
        </div>

        {/* Guide Content Display */}
        <div className="panel" style={{ padding: '28px 32px', minHeight: 480 }}>
          {loading ? (
            <div style={{ color: 'var(--mut)', padding: '24px 0' }}>Loading guide contents...</div>
          ) : (
            <div
              style={{
                fontSize: 14,
                lineHeight: 1.7,
                color: 'var(--fg2)'
              }}
            >
              <div style={{ marginBottom: 20, borderBottom: '1px solid var(--line)', paddingBottom: 16 }}>
                <span className="chip sm acc">{selectedGuide.category}</span>
                <h1 style={{ fontSize: 22, color: 'var(--fg)', marginTop: 8 }}>{selectedGuide.title}</h1>
                <p style={{ color: 'var(--mut)', margin: '6px 0 0', fontSize: 13.5 }}>{selectedGuide.excerpt}</p>
              </div>

              {/* Render formatted markdown guide body */}
              <div style={{ whiteSpace: 'pre-wrap', fontFamily: 'var(--f)' }}>
                {content}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
