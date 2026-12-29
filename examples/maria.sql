SELECT c.name, d.name
FROM customers c
JOIN orders o ON o.customer_id = c.id
JOIN drivers d ON d.id = o.driver_id
WHERE o.status = 'PAID';
