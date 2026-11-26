-- Deterministic pagination: created_at alone can tie (same-millisecond
-- inserts), leaving page order undefined between two identical requests.
-- Replaces idx_orders_status_created with the id DESC tie-breaker the
-- query now sorts by (see OrderRepository.findByStatus...OrderByCreatedAtDescIdDesc).
DROP INDEX idx_orders_status_created;
CREATE INDEX idx_orders_status_created_id ON orders (status, created_at DESC, id DESC);
