CREATE TABLE customers (id INT PRIMARY KEY, name TEXT NOT NULL);
CREATE TABLE drivers   (id INT PRIMARY KEY, name TEXT NOT NULL);
CREATE TABLE orders (
  id INT PRIMARY KEY,
  customer_id INT NOT NULL REFERENCES customers(id),
  driver_id INT REFERENCES drivers(id),
  status TEXT NOT NULL
);
INSERT INTO customers VALUES (1, 'Alex'), (2, 'Maria');
INSERT INTO drivers VALUES (1, 'Sam');
INSERT INTO orders VALUES (11, 1, 1, 'PAID'), (12, 2, NULL, 'PAID');

-- More people, so that every kind of answer can be tried with examples/maria.sql.
INSERT INTO customers VALUES (3, 'Nina'), (4, 'Omar'), (5, 'Lee'), (6, 'John'), (7, 'Kevin');
INSERT INTO orders VALUES
  (13, 4, 1, 'UNPAID'),    -- Omar: the filter removes the order
  (14, 5, NULL, 'PAID'),   -- Lee: one order has no driver ...
  (15, 5, 1, 'UNPAID'),    --      ... and the other is removed by the filter
  (16, 6, NULL, 'UNPAID'), -- John: both problems on one order
  (17, 7, NULL, 'PAID'),   -- Kevin: one bad order ...
  (18, 7, 1, 'PAID');      --        ... and one good one, which is enough
