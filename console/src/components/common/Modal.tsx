import React from 'react';
import * as DialogPrimitive from '@radix-ui/react-dialog';

interface ModalProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description?: string;
  children: React.ReactNode;
  maxWidth?: number | string;
}

export const Modal: React.FC<ModalProps> = ({
  open,
  onOpenChange,
  title,
  description,
  children,
  maxWidth = 560
}) => {
  return (
    <DialogPrimitive.Root open={open} onOpenChange={onOpenChange}>
      <DialogPrimitive.Portal>
        <DialogPrimitive.Overlay
          style={{
            position: 'fixed',
            inset: 0,
            backgroundColor: 'rgba(0, 0, 0, 0.72)',
            backdropFilter: 'blur(4px)',
            zIndex: 100,
            animation: 'rise 0.15s ease-out'
          }}
        />
        <DialogPrimitive.Content
          style={{
            position: 'fixed',
            top: '50%',
            left: '50%',
            transform: 'translate(-50%, -50%)',
            width: '92vw',
            maxWidth,
            maxHeight: '88vh',
            overflowY: 'auto',
            background: 'var(--s1)',
            border: '1px solid var(--line2)',
            borderRadius: 14,
            padding: '24px 28px',
            boxShadow: '0 24px 48px rgba(0, 0, 0, 0.5)',
            zIndex: 101,
            animation: 'rise 0.2s var(--ease)'
          }}
        >
          <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', marginBottom: 16 }}>
            <div>
              <DialogPrimitive.Title style={{ margin: 0, fontSize: 18, fontWeight: 600, color: 'var(--fg)' }}>
                {title}
              </DialogPrimitive.Title>
              {description && (
                <DialogPrimitive.Description style={{ margin: '4px 0 0', fontSize: 13, color: 'var(--mut)' }}>
                  {description}
                </DialogPrimitive.Description>
              )}
            </div>
            <DialogPrimitive.Close
              style={{
                background: 'none',
                border: 0,
                color: 'var(--faint)',
                cursor: 'pointer',
                padding: 4,
                borderRadius: 4
              }}
              aria-label="Close dialog"
            >
              <svg width="18" height="18" viewBox="0 0 24 24" stroke="currentColor" fill="none" strokeWidth="2">
                <line x1="18" y1="6" x2="6" y2="18" />
                <line x1="6" y1="6" x2="18" y2="18" />
              </svg>
            </DialogPrimitive.Close>
          </div>
          <div>{children}</div>
        </DialogPrimitive.Content>
      </DialogPrimitive.Portal>
    </DialogPrimitive.Root>
  );
};
