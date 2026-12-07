import React from 'react';
import { Modal } from './Modal';

interface ConfirmDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description: string;
  confirmLabel?: string;
  confirmDanger?: boolean;
  onConfirm: () => void;
  loading?: boolean;
}

export const ConfirmDialog: React.FC<ConfirmDialogProps> = ({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel = "Confirm",
  confirmDanger = false,
  onConfirm,
  loading = false
}) => {
  return (
    <Modal open={open} onOpenChange={onOpenChange} title={title} description={description} maxWidth={440}>
      <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 24 }}>
        <button className="btn" onClick={() => onOpenChange(false)} disabled={loading}>
          Cancel
        </button>
        <button
          className={`btn ${confirmDanger ? 'danger' : 'pri'}`}
          onClick={() => {
            onConfirm();
            onOpenChange(false);
          }}
          disabled={loading}
        >
          {loading ? "Processing..." : confirmLabel}
        </button>
      </div>
    </Modal>
  );
};
