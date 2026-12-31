-- The step of the trace that caused the event. The core has its own copy of this change in V24.
ALTER TABLE platform.outbox_event ADD COLUMN trace_parent VARCHAR(55);
