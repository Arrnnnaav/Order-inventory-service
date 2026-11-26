-- Backstop for the application-level duplicate-productId rejection added
-- in OrderService.place() (iteration 2 of iteration_results/): that check
-- covers the one path that exists today, but a database constraint is
-- what actually guarantees the invariant against any future writer that
-- doesn't go through OrderService.place().
ALTER TABLE order_items ADD CONSTRAINT uq_order_items_order_product UNIQUE (order_id, product_id);
