-- Run only against the intended NoonGill database after taking a backup.
BEGIN;
DELETE FROM route_edges;
DELETE FROM route_nodes;
UPDATE buildings SET floor_count = 0, basement_floor_count = 0;
COMMIT;
