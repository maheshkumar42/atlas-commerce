// What customers do in a shop: most of them look around, and a few of them buy.
//
// ORDERS customers per second arrive, whether or not Atlas is still busy with the others. That is how
// real customers behave, and it shows when Atlas cannot keep up.
import http from 'k6/http';
import { SharedArray } from 'k6/data';
import exec from 'k6/execution';
import { randomIntBetween, randomItem, uuidv4 } from './random.js';

// One list for each kind of data, because k6 copies the element on every access. A single element with
// everything in it once cost more processor time than Atlas.
function list(name) {
  return new SharedArray(name, () => JSON.parse(open('/run/data.json'))[name]);
}
const customers = list('customers');
const products = list('products');
const skus = list('skus');
const words = list('words');

const url = __ENV.URL;
const orders = Number(__ENV.ORDERS);
const duration = __ENV.DURATION;

function every(rate, run) {
  return {
    executor: 'constant-arrival-rate',
    rate,
    duration,
    exec: run,
    preAllocatedVUs: Math.min(300, 10 + rate),
    maxVUs: 300,
    gracefulStop: '20s',
  };
}

export const options = {
  scenarios: {
    look: every(orders * 20, 'look'),
    cart: every(orders * 4, 'cart'),
    order: every(orders, 'order'),
  },
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
  // These make k6 report each kind of request on its own.
  thresholds: Object.fromEntries(
    ['product', 'search', 'newest', 'cart', 'add', 'order'].flatMap((name) => [
      [`http_req_duration{name:${name}}`, ['max>=0']],
      [`http_req_failed{name:${name}}`, ['rate>=0']],
    ]),
  ),
};

/** Each customer does one thing at a time, so that nobody orders a cart that changes. */
function customer(part) {
  const half = customers.length / 2;
  return customers[part * half + (exec.scenario.iterationInTest % half)];
}

function params(name, token, headers = {}) {
  if (token) {
    headers.Authorization = `Bearer ${token}`;
    headers['Content-Type'] = 'application/json';
  }
  return { headers, tags: { name }, timeout: '25s' };
}

/** run.py counts the lines that this prints. */
function expect(response, status) {
  if (response.status !== status) {
    let reason = response.error;
    try {
      reason = response.json('detail');
    } catch {
      // No answer, or not from Atlas.
    }
    console.error(`FAILED ${response.request.method} ${response.status} ${reason}`);
  }
  return response.status === status;
}

export function look() {
  const kind = randomIntBetween(1, 10);
  if (kind <= 6) {
    expect(http.get(`${url}/products/${randomItem(products)}`, params('product')), 200);
  } else if (kind <= 9) {
    expect(http.get(`${url}/products?q=${randomItem(words)}`, params('search')), 200);
  } else {
    expect(http.get(`${url}/products`, params('newest')), 200);
  }
}

export function cart() {
  expect(http.get(`${url}/cart`, params('cart', customer(0))), 200);
}

export function order() {
  const token = customer(1);
  const item = `${url}/cart/items/${randomItem(skus)}`;
  const cart = http.put(item, '{"quantity": 2}', params('add', token));
  if (!expect(cart, 200)) {
    return;
  }
  const body = {
    shippingAddress: {
      recipient: 'Load Test',
      line1: '1 Main St',
      city: 'Austin',
      region: 'TX',
      postalCode: '78701',
      country: 'US',
    },
    expectedTotal: cart.json('totals.total.amount'),
    paymentToken: 'tok_approved',
  };
  const response = http.post(
    `${url}/orders`,
    JSON.stringify(body),
    params('order', token, { 'Idempotency-Key': uuidv4() }),
  );
  expect(response, 201);
}
