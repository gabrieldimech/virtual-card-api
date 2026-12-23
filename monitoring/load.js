// Load test behind the numbers in the README (Scaling). Needs the rate limits raised, or most requests get 429:
// start the app with --virtual-card.rate-limit.per-client.burst, .per-client.requests, .per-ip.burst and .per-ip.requests
// all set to 100000000.
// docker run --rm -i --network host -e SCENARIO=payments -e USERS=6400 grafana/k6:2.4.0 run - < monitoring/load.js
//
// SCENARIO: mixed (reads, history, spends, top-ups over 1,000 cards), payments (spends over 1,000 cards)
// or busy-card (spends on one card). Each user sends a request, waits 0.5 to 1.5 s and repeats.
// The run passes if 95% of requests finish within 500 ms and fewer than 1% fail.
import http from 'k6/http';
import { sleep } from 'k6';

const BASE = `${__ENV.BASE_URL || 'http://localhost:8080'}/api/v1/cards`;
const SCENARIO = __ENV.SCENARIO || 'mixed';
const CARDS = SCENARIO === 'busy-card' ? 1 : 1000;

// A decline (422) is a correct answer, not a failure
http.setResponseCallback(http.expectedStatuses(200, 201, 422));

export const options = {
  setupTimeout: '5m',
  scenarios: {
    load: {
      executor: 'ramping-vus',
      stages: [
        { duration: '10s', target: Number(__ENV.USERS || 100) },
        { duration: __ENV.HOLD || '60s', target: Number(__ENV.USERS || 100) },
      ],
      gracefulRampDown: '5s',
    },
  },
  thresholds: {
    'http_req_duration{scenario:load}': ['p(95)<500'],
    'http_req_failed{scenario:load}': ['rate<0.01'],
  },
  summaryTrendStats: ['med', 'p(95)', 'p(99)'],
};

function post(url, body, key) {
  return http.post(url, JSON.stringify(body), {
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
  });
}

export function setup() {
  const run = Date.now();
  const requests = [...Array(CARDS).keys()].map((i) => ['POST', BASE,
    JSON.stringify({ cardholderName: 'Load Test', initialBalance: 10000 }),
    { headers: { 'Content-Type': 'application/json', 'Idempotency-Key': `${run}-card-${i}` } }]);
  return { run, cards: http.batch(requests).map((r) => r.json('id')) };
}

export default function (data) {
  const card = `${BASE}/${data.cards[Math.floor(Math.random() * CARDS)]}`;
  const key = `${data.run}-${__VU}-${__ITER}`;
  const dice = SCENARIO === 'mixed' ? Math.random() : 0.75;
  if (dice < 0.5) {
    http.get(card);
  } else if (dice < 0.7) {
    http.get(`${card}/transactions`);
  } else if (dice < 0.95) {
    post(`${card}/spend`, { amount: 0.01, currency: 'EUR' }, key);
  } else {
    post(`${card}/top-ups`, { amount: 0.01, currency: 'EUR' }, key);
  }
  sleep(0.5 + Math.random());
}
