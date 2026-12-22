-- The W3C traceparent of the request that wrote each event, so its trace continues in the consumer.
ALTER TABLE outbox ADD COLUMN trace_parent text;
