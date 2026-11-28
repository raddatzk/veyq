-- A member left this TENANT scope themself since its last rotation (ADR 0014 § 8, uc.spaces.leave-space): its owners'
-- rows read `compromiseRotation: departed` until the commit of the scope's next rotation clears it. Set only on a
-- TENANT scope; every existing row starts false - no leave happened before this column.
ALTER TABLE veyq_scope ADD COLUMN member_left BOOLEAN NOT NULL DEFAULT FALSE;
