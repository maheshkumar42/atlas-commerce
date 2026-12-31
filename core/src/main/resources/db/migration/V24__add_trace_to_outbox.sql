-- The step of the trace that caused the event. The other services have it from platform V2.
ALTER TABLE platform.outbox_event ADD COLUMN trace_parent VARCHAR(55);
