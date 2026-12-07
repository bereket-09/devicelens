-- Directory filter on the binding states operators chase (pending, conflict, stale, no number): a small
-- partial index, maintained only for those rows, so confirmed subscribers' updates do not pay for it.
CREATE INDEX CONCURRENTLY IF NOT EXISTS subscriber_unconfirmed ON subscriber (tenant, binding_state, last_seen DESC, imsi DESC)
    WHERE binding_state <> 'CONFIRMED';
