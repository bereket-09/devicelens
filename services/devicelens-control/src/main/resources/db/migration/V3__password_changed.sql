-- Tokens issued before a password change are no longer accepted.
ALTER TABLE app_user ADD COLUMN password_changed_at timestamptz;
