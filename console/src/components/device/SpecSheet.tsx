import React from 'react';

interface SpecSheetProps {
  specs?: Record<string, Record<string, string>>;
}

export const SpecSheet: React.FC<SpecSheetProps> = ({ specs = {} }) => {
  const sections = Object.entries(specs);

  return (
    <div className="panel" style={{ padding: '16px 24px' }}>
      <div
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(320px, 1fr))',
          gap: '0 40px'
        }}
      >
        {sections.map(([sectionTitle, entries]) => (
          <div key={sectionTitle} style={{ padding: '6px 0 14px' }}>
            <h4
              style={{
                font: '500 11px var(--m)',
                letterSpacing: '0.12em',
                textTransform: 'uppercase',
                color: 'var(--faint)',
                margin: '12px 0 6px'
              }}
            >
              {sectionTitle}
            </h4>
            <dl
              style={{
                display: 'grid',
                gridTemplateColumns: '120px minmax(0, 1fr)',
                margin: 0
              }}
            >
              {Object.entries(entries).map(([key, val]) => (
                <React.Fragment key={key}>
                  <dt
                    style={{
                      padding: '8px 0',
                      borderBottom: '1px solid var(--line)',
                      color: 'var(--mut)',
                      fontSize: 13
                    }}
                  >
                    {key}
                  </dt>
                  <dd
                    style={{
                      margin: 0,
                      padding: '8px 0',
                      borderBottom: '1px solid var(--line)',
                      color: 'var(--fg)',
                      fontSize: 13,
                      minWidth: 0
                    }}
                  >
                    {val}
                  </dd>
                </React.Fragment>
              ))}
            </dl>
          </div>
        ))}
      </div>
    </div>
  );
};
