import React from 'react';

interface PageHeaderProps {
  breadcrumbs?: { label: string; href?: string }[];
  title: string | React.ReactNode;
  subtitle?: string | React.ReactNode;
  badges?: React.ReactNode;
  actions?: React.ReactNode;
  monoTitle?: boolean;
}

export const PageHeader: React.FC<PageHeaderProps> = ({
  breadcrumbs = [],
  title,
  subtitle,
  badges,
  actions,
  monoTitle = false
}) => {
  return (
    <div className="ph rise">
      <div>
        {breadcrumbs.length > 0 && (
          <div className="crumbs">
            {breadcrumbs.map((b, i) => (
              <React.Fragment key={i}>
                {i > 0 && <span> / </span>}
                {i === breadcrumbs.length - 1 ? (
                  <b>{b.label}</b>
                ) : (
                  <span>{b.label}</span>
                )}
              </React.Fragment>
            ))}
          </div>
        )}

        <h1 className={monoTitle ? 'mono' : ''}>
          {title}
        </h1>

        {subtitle && (
          <div className="sub" style={{ marginTop: 4 }}>
            {subtitle}
          </div>
        )}

        {badges && (
          <div className="row" style={{ marginTop: 10 }}>
            {badges}
          </div>
        )}
      </div>

      {actions && (
        <div className="row">
          {actions}
        </div>
      )}
    </div>
  );
};
