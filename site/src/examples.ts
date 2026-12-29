const CUSTOMERS_WITH_ORDERS = `SELECT c.name, o.id
FROM customers c
JOIN orders o ON o.customer_id = c.id`;

const PAID_ORDERS = `SELECT c.name, d.name
FROM customers c
JOIN orders o ON o.customer_id = c.id
JOIN drivers d ON d.id = o.driver_id
WHERE o.status = 'PAID'`;

/** Each example sets the query and the customer who should be in the results. */
export const EXAMPLES = [
  { name: 'Paid orders', query: PAID_ORDERS, customer: 2 },
  { name: 'Two reasons', query: PAID_ORDERS, customer: 6 },
  { name: 'Customers with orders', query: CUSTOMERS_WITH_ORDERS, customer: 3 },
  { name: 'Unpaid orders', query: `${CUSTOMERS_WITH_ORDERS}\nWHERE o.status = 'UNPAID'`, customer: 1 },
  { name: 'Orders with no driver', query: `${CUSTOMERS_WITH_ORDERS}\nWHERE o.driver_id IS NULL`, customer: 4 },
  { name: 'Not missing', query: PAID_ORDERS, customer: 7 },
  { name: 'A query it refuses', customer: 2, query: `SELECT c.name, COUNT(*)
FROM customers c
JOIN orders o ON o.customer_id = c.id
GROUP BY c.name` },
] as const;
