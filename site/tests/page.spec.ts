import { expect, test, type Locator, type Page } from '@playwright/test';

const problems: string[] = [];

test.beforeEach(async ({ page, baseURL }) => {
  problems.length = 0;
  page.on('pageerror', error => problems.push(error.message));
  page.on('console', message => {
    // The browser logs every refused request. Tests that cause one on purpose check it themselves.
    if (message.type() === 'error' && !message.text().startsWith('Failed to load resource')) problems.push(message.text());
  });
  page.on('request', request => {
    if (!request.url().startsWith(baseURL!)) problems.push('asked another website: ' + request.url());
  });
  await page.goto('/');
  await expect(status(page)).toHaveText('Maria is missing, so its block floats above an empty spot.');
});

test.afterEach(async ({ page }) => {
  expect(problems).toEqual([]);
  // Nothing may be wider than the screen, whatever the test left on it.
  expect(await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBe(0);
});

const query = (page: Page) => page.getByLabel('SQL query');
const go = (page: Page) => page.getByRole('button', { name: 'Find out why' });
const answer = (page: Page) => page.getByRole('main');
const status = (page: Page) => page.getByRole('status');
const button = (where: Page | Locator, name: string) => where.getByRole('button', { name, exact: true });
const section = (page: Page, title: string) =>
  answer(page).locator('section').filter({ has: page.getByRole('heading', { name: title, exact: true }) });
const solidBlocks = (page: Page) => page.locator('svg .block.in text').allTextContents().then(names => names.sort());

const examples = [
  { name: 'Paid orders', message: 'Maria is missing because order 12 has no driver assigned.', marks: ['d.id = o.driver_id'],
    fix: 'Keep rows that have no matching driver.', tested: 'Tested: Maria now appears, along with 2 other new rows.' },
  { name: 'Two reasons', message: 'John is missing for 2 reasons:', marks: ['d.id = o.driver_id', "o.status = 'PAID'"],
    fix: "Keep rows that have no matching driver and stop filtering on the order's status.",
    tested: 'Tested: John now appears, along with 5 other new rows.' },
  { name: 'Customers with orders', message: 'Nina is missing because Nina has no matching order.', marks: ['o.customer_id = c.id'],
    fix: 'Keep rows that have no matching order.', tested: 'Tested: Nina now appears.' },
  { name: 'Unpaid orders', message: 'Alex is missing because order 11 has status PAID, but the query only keeps UNPAID.',
    marks: ["o.status = 'UNPAID'"], fix: "Stop filtering on the order's status.",
    tested: 'Tested: Alex now appears, along with 4 other new rows.' },
  { name: 'Orders with no driver', marks: ['o.driver_id IS NULL'],
    message: 'Omar is missing because order 13 has a driver assigned, but the query only keeps orders without one.',
    fix: "Stop filtering on the order's driver.", tested: 'Tested: Omar now appears, along with 3 other new rows.' },
  { name: 'Not missing', message: 'Kevin is not missing. The query already returns this row.', marks: [], fix: null, tested: null },
  { name: 'A query it refuses', message: 'This tool does not support GROUP BY yet.', marks: [], fix: null, tested: null },
];

for (const example of examples) {
  test(`example: ${example.name}`, async ({ page }) => {
    await button(page, example.name).click();
    await expect(button(page, example.name)).toHaveAttribute('aria-pressed', 'true');
    await go(page).click();
    await expect(answer(page).getByRole('heading', { level: 2 })).toHaveText(example.message);
    await expect(answer(page)).toBeInViewport();
    expect(await page.locator('mark').allTextContents()).toEqual(example.marks);
    const fix = section(page, 'Suggested fix');
    if (example.fix === null) {
      await expect(fix).toHaveCount(0);
    } else {
      await expect(fix).toContainText(example.fix);
      await expect(fix).toContainText(example.tested!);
    }
  });
}

test('lists both of John\'s reasons and marks the removed line', async ({ page }) => {
  await button(page, 'Two reasons').click();
  await go(page).click();
  await expect(answer(page).getByRole('listitem').filter({ hasText: /^Order 16/ })).toHaveText([
    'Order 16 has no driver assigned.', 'Order 16 has status UNPAID, but the query only keeps PAID.']);
  await expect(answer(page)).toContainText('Both must be solved.');
  await expect(answer(page).locator('del')).toHaveText("WHERE o.status = 'PAID'");
  await expect(section(page, 'How we found it').getByRole('listitem').first()).toHaveText('Found John in customers.');
});

test('says what it can read when it refuses a query', async ({ page }) => {
  await button(page, 'A query it refuses').click();
  await expect(status(page)).toHaveText('This tool does not support GROUP BY yet.');
  await go(page).click();
  await expect(answer(page)).toContainText('TraceRow reads one SELECT, with JOIN … ON and WHERE conditions joined by AND.');
  await expect(answer(page).getByRole('table')).toHaveCount(0);
});

test('says so when there is no simple fix', async ({ page }) => {
  await query(page).fill('SELECT c.name FROM orders o JOIN customers c ON c.id = o.customer_id');
  await button(page, 'Nina').click();
  await go(page).click();
  await expect(section(page, 'Suggested fix'))
    .toContainText('We found no simple change to the joins or filters that brings this row back.');
  await expect(button(page, 'Copy the query')).toHaveCount(0);
});

test('a change to the query or the pick clears the old answer', async ({ page }) => {
  await go(page).click();
  await expect(answer(page)).toContainText('Maria is missing');
  await query(page).press('End');
  await query(page).pressSequentially(' ');
  await expect(answer(page)).toBeEmpty();
  await expect(page.locator('mark')).toHaveCount(0);

  await go(page).click();
  await expect(answer(page)).toContainText('Maria is missing');
  await button(page, 'Lee').click();
  await expect(answer(page)).toBeEmpty();
});

test('an answer that comes too late is not shown', async ({ page }) => {
  let release = () => {};
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/explain', async route => { await held; await route.continue().catch(() => {}); });
  await go(page).click();
  await expect(button(page, 'Checking…')).toBeVisible();
  await button(page, 'Lee').click();
  await expect(go(page)).toBeVisible();
  release();
  await page.waitForTimeout(500);
  await expect(answer(page)).toBeEmpty();
});

test('the blocks follow the query, with one request after typing stops', async ({ page }) => {
  expect(await solidBlocks(page)).toEqual(['Alex', 'Kevin']);
  let requests = 0;
  page.on('request', request => { if (request.url().endsWith('/results')) requests++; });
  await query(page).press('Control+End');
  await query(page).pressSequentially(" AND c.name = 'Alex'", { delay: 20 });
  await expect.poll(() => solidBlocks(page)).toEqual(['Alex']);
  expect(requests).toBe(1);

  await button(page, 'Alex').click();
  await expect(status(page)).toHaveText('Alex is in the results, so its block sits in place.');
  await expect(page.locator('svg .block.pick text')).toHaveText('Alex');
});

test('orders and drivers can be picked too', async ({ page }) => {
  await button(page, 'Orders').click();
  await expect(page.getByRole('heading', { name: 'Each block is one order' })).toBeVisible();
  await expect(status(page)).toHaveText('Order 11 is in the results, so its block sits in place.');
  await button(page, 'Order 13').click();
  await go(page).click();
  await expect(answer(page)).toContainText('Order 13 is missing because order 13 has status UNPAID');
  await expect(answer(page)).toContainText('Tested: order 13 now appears');

  await button(page, 'Customers with orders').click();
  await button(page, 'Drivers').click();
  await expect(status(page)).toHaveText('The query does not use the table "drivers".');
});

test('shows the new results and goes back', async ({ page }) => {
  await go(page).click();
  const names = () => answer(page).getByRole('row').locator('td:first-child').allTextContents();
  await expect(page.getByRole('heading', { name: 'What the query returns now' })).toBeVisible();
  expect(await names()).toEqual(['Alex', 'Kevin']);
  await button(page, 'See the new results').click();
  await expect(page.getByRole('heading', { name: 'Results after the fix' })).toBeInViewport();
  expect(await names()).toEqual(['Alex', 'Maria', 'Lee', 'Kevin', 'Kevin']);
  await expect(answer(page).getByRole('row', { name: 'Maria' })).toContainText('empty');
  expect(await solidBlocks(page)).toEqual(['Alex', 'Kevin', 'Lee', 'Maria']);
  await expect(status(page)).toHaveText('Maria is in the results after the fix.');
  await button(page, 'Back to the current results').click();
  expect(await names()).toEqual(['Alex', 'Kevin']);
});

test('copies the fixed query', async ({ page }) => {
  await go(page).click();
  await button(page, 'Copy the query').click();
  await expect(button(page, 'Copied')).toBeVisible();
  const copied = await page.evaluate(() => navigator.clipboard.readText());
  expect(copied.replaceAll('\r\n', '\n')).toBe(['SELECT c.name, d.name', 'FROM customers c', 'JOIN orders o ON o.customer_id = c.id',
    'LEFT JOIN drivers d ON d.id = o.driver_id', "WHERE o.status = 'PAID'"].join('\n'));
  await expect(button(page, 'Copy the query')).toBeVisible();
});

const failures = [
  { what: 'too many requests', reply: { status: 429, json: { message: 'You have asked a lot of questions. Try again in a minute.' } },
    shown: 'You have asked a lot of questions. Try again in a minute.' },
  { what: 'too many requests for the host', reply: { status: 429, body: 'Too Many Requests' },
    shown: 'You have asked a lot of questions. Try again in a minute.' },
  { what: 'busy', reply: { status: 503, json: { message: 'TraceRow is busy right now. Try again in a moment.' } },
    shown: 'TraceRow is busy right now. Try again in a moment.' },
  { what: 'a problem on our side', reply: { status: 500, body: '<h1>Internal error</h1>' },
    shown: 'Something went wrong on our side. Your query is still here, so try again.' },
  { what: 'no connection', reply: null, shown: 'TraceRow could not be reached. Your query is still here, so try again.' },
];

for (const failure of failures) {
  test(`explains ${failure.what}, and works again afterwards`, async ({ page }) => {
    await page.route('**/explain', route => failure.reply ? route.fulfill(failure.reply) : route.abort());
    await go(page).click();
    await expect(answer(page)).toHaveText(failure.shown);
    await expect(query(page)).toHaveValue(/^SELECT c\.name, d\.name/);
    await page.unroute('**/explain');
    await go(page).click();
    await expect(answer(page)).toContainText('Maria is missing');
  });
}

test('the page does not jump when the blocks arrive', async ({ page }) => {
  let release = () => {};
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/results', async route => { await held; await route.continue(); });
  await page.reload();
  await expect(button(page, 'Maria')).toBeVisible();
  const before = await go(page).boundingBox();
  release();
  await expect(status(page)).toContainText('Maria is missing');
  expect(await go(page).boundingBox()).toEqual(before);
});

test('blocks move to their new place instead of being swapped', async ({ page }) => {
  const maria = await page.locator('svg .block', { hasText: 'Maria' }).elementHandle();
  await button(page, 'Orders with no driver').click();
  await expect(status(page)).toContainText('Omar is missing');
  expect(await maria!.evaluate(block => block.isConnected && block.classList.contains('in'))).toBe(true);
  expect(await page.evaluate(() => document.getAnimations()
    .filter(move => move instanceof CSSTransition && (move.effect as KeyframeEffect).target?.closest('svg')).length)).toBeGreaterThan(0);
});

test('the pick and the blocks change at the same moment', async ({ page }) => {
  let release = () => {};
  const held = new Promise<void>(resolve => { release = resolve; });
  await page.route('**/results', async route => { await held; await route.continue(); });
  await button(page, 'Orders with no driver').click();
  await page.waitForTimeout(200);
  await expect(page.locator('svg .block.pick text')).toHaveText('Maria');
  await expect(status(page)).toContainText('Maria is missing');
  release();
  await expect(page.locator('svg .block.pick text')).toHaveText('Omar');
  expect(await solidBlocks(page)).toEqual(['John', 'Kevin', 'Lee', 'Maria']);
});

const sentences = ['Maria is missing', 'John is missing', 'Nina is missing', 'Alex is missing', 'Omar is missing', 'Kevin is in the results',
  'This tool does not support GROUP BY yet.'];

for (const width of [320, 390, 500, 768, 950, 1024, 1110, 1440]) {
  test(`the page stays still when switching between examples, ${width} wide`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    const before = await go(page).boundingBox();
    for (const [i, example] of examples.entries()) {
      await button(page, example.name).click();
      expect(await go(page).boundingBox(), example.name).toEqual(before);
      await expect(status(page)).toContainText(sentences[i]!);
      expect(await go(page).boundingBox(), example.name + ', with its blocks').toEqual(before);
    }
  });
}

test('a pasted query that is too long is refused, not cut', async ({ page }) => {
  const start = 'SELECT name FROM customers WHERE id <> 100';
  const long = start.padEnd(5000) + " AND name = 'Alex'";
  await page.evaluate(text => navigator.clipboard.writeText(text), long);
  await query(page).press('Control+a');
  await query(page).press('Control+v');
  await expect(query(page)).toHaveValue(long);
  await go(page).click();
  await expect(answer(page)).toContainText('The query is too long. The limit is 5000 characters.');
});

test('the blocks claim nothing when the results are not known', async ({ page }) => {
  await expect(page.getByText('Not in the results')).toBeVisible();
  await button(page, 'A query it refuses').click();
  await expect(status(page)).toHaveText('This tool does not support GROUP BY yet.');
  await expect(page.locator('svg .block.in, svg .block.pick')).toHaveCount(0);
  await expect(page.getByText('Not in the results')).toBeHidden();
  await button(page, 'Paid orders').click();
  await expect(page.locator('svg .block.pick text')).toHaveText('Maria');
  await expect(page.getByText('Not in the results')).toBeVisible();
});

test('the blocks catch up after an answer when they could not be loaded', async ({ page }) => {
  await page.route('**/results', route => route.fulfill({ status: 429, json: { message: 'Try again in a minute.' } }));
  await button(page, 'Customers with orders').click();
  await button(page, 'Alex').click();
  await expect(status(page)).toHaveText('Try again in a minute.');
  await page.unroute('**/results');
  await go(page).click();
  await expect(answer(page)).toContainText('Alex is not missing.');
  await expect(status(page)).toHaveText('Alex is in the results, so its block sits in place.');
});

test('screen readers are told the answer', async ({ page }) => {
  // They only read out changes inside a part of the page that was already there.
  const region = answer(page).locator('[aria-live=polite]');
  await expect(region).toHaveCount(1);
  const before = await region.elementHandle();
  await button(page, 'Two reasons').click();
  await go(page).click();
  await expect(region).toContainText('John is missing for 2 reasons:');
  await expect(region).toContainText('Both must be solved.');
  await expect(region.getByRole('table')).toHaveCount(0);
  expect(await before!.evaluate(element => element.isConnected && element.textContent!.includes('John'))).toBe(true);
});

test('says it is starting up when the server takes a while to wake', async ({ page }) => {
  let release = () => {};
  const held = new Promise<void>(resolve => { release = resolve; });
  let updates = 0;
  await page.route('**/tables', async route => { await held; await route.continue(); });
  await page.route('**/results', async route => { updates++; await route.continue(); });
  await page.reload();
  const before = await go(page).boundingBox();
  await expect(status(page)).toHaveText('TraceRow is starting up. This can take about 10 seconds.');
  expect((await go(page).boundingBox())!.width).toBe(before!.width);
  // A second request now could make the host start a second copy of the server.
  expect(updates).toBe(0);
  release();
  await expect(status(page)).toContainText('Maria is missing');
  expect(updates).toBe(1);
});

test('can start again when the server could not be reached at first', async ({ page }) => {
  await page.route('**/tables', route => route.abort());
  await page.reload();
  await expect(page.getByRole('alert')).toContainText('TraceRow could not be reached.');
  // Without the tables there is no one to ask about yet.
  await go(page).click({ force: true });
  await expect(go(page)).toHaveAttribute('aria-disabled', 'true');
  await page.waitForTimeout(500);
  await expect(answer(page)).toBeEmpty();
  await page.unroute('**/tables');
  await button(page, 'Try again').click();
  await expect(button(page, 'Maria')).toBeVisible();
});

test('works with only a keyboard', async ({ page }) => {
  const tabTo = async (target: Locator) => {
    for (let i = 0; i < 40; i++) {
      await page.keyboard.press('Tab');
      if (await target.evaluate(element => element === document.activeElement)) return;
    }
    throw new Error('Tab never reached it');
  };
  await tabTo(button(page, 'Two reasons'));
  await page.keyboard.press('Enter');
  await tabTo(query(page));
  await tabTo(button(page, 'Lee'));
  await page.keyboard.press('Space');
  await expect(button(page, 'Lee')).toBeFocused();
  await tabTo(go(page));
  await page.keyboard.press('Enter');
  await expect(answer(page)).toContainText('Lee is missing for 2 reasons:');
  await expect(go(page)).toBeFocused();
  await tabTo(button(page, 'See the new results'));
  await page.keyboard.press('Enter');
  await expect(button(page, 'Back to the current results')).toBeFocused();
  await tabTo(page.getByText('See the sample data'));
  await page.keyboard.press('Enter');
  await expect(page.getByRole('columnheader', { name: 'customer_id' })).toBeVisible();
});

test('text from a query is never run as page code', async ({ page }) => {
  const code = '<img src=x onerror=alert(1)>';
  page.on('dialog', () => problems.push('ran code'));
  await query(page).fill(`SELECT c.name AS "x" FROM customers c WHERE c.name = '${code}'`);
  await go(page).click();
  await expect(answer(page)).toContainText(code);
  await expect(page.locator('mark')).toHaveText(`c.name = '${code}'`);
  await expect(page.locator('img')).toHaveCount(0);
});

test('a very long query and answer still fit', async ({ page }) => {
  const filters = Array.from({ length: 150 }, (_, i) => `o.id > ${100 + i}`).join(' AND ');
  await query(page).fill(`SELECT ${'c.name, '.repeat(12)}c.id FROM customers c JOIN orders o ON o.customer_id = c.id WHERE ${filters}`);
  await go(page).click();
  await expect(answer(page)).toContainText('Maria is missing for 150 reasons:');
  await expect(answer(page)).toContainText('130 more reasons are not shown.');
  const box = (await query(page).boundingBox())!;
  const text = await query(page).evaluate((element: HTMLTextAreaElement) => element.scrollHeight);
  expect(text).toBeLessThanOrEqual(Math.ceil(box.height));
});

test('nothing moves for people who asked for less movement', async ({ page }) => {
  const moving = () => page.evaluate(() => document.getAnimations().length);
  expect(await moving()).toBeGreaterThan(0);
  await page.emulateMedia({ reducedMotion: 'reduce' });
  expect(await moving()).toBe(0);
});
