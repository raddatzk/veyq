-- A tenant's mail has no send switch (ADR 0055 § 1): it sends as soon as its relay is complete. A tenant that had
-- complete settings with the switch off sends from here on.
ALTER TABLE veyq_tenant_mail_settings DROP COLUMN enabled;
