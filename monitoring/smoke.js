// A small, steady load for watching the dashboards: about 30 requests per second, under the default rate limits.
// docker run --rm -i --network host grafana/k6:2.4.0 run - < monitoring/smoke.js
import http from 'k6/http';
import { check } from 'k6';

const BASE = `${__ENV.BASE_URL || 'http://localhost:8080'}/api/v1/cards`;
const CARDS = 10;

export const options = {
  scenarios: {
    steady: {
      executor: 'constant-arrival-rate',
      rate: 30,
      timeUnit: '1s',
      duration: __ENV.DURATION || '10m',
      preAllocatedVUs: 20,
    },
  },
};

function params(key) {
  return { headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key }, tags: { name: 'request' } };
}

export function setup() {
  const run = Date.now();
  const cards = [];
  for (let i = 0; i < CARDS; i++) {
    const response = http.post(BASE, JSON.stringify({ cardholderName: 'Smoke Test', initialBalance: 500 }), params(`${run}-card-${i}`));
    check(response, { 'card created': (r) => r.status === 201 });
    cards.push(response.json('id'));
  }
  return { run, cards };
}

// Half reads, then history, spends (some declined once a card runs low), top-ups and a few replays
export default function (data) {
  const card = `${BASE}/${data.cards[Math.floor(Math.random() * CARDS)]}`;
  const key = `${data.run}-${__VU}-${__ITER}`;
  const dice = Math.random();
  let response;
  if (dice < 0.5) {
    response = http.get(card, { tags: { name: 'card' } });
  } else if (dice < 0.6) {
    response = http.get(`${card}/transactions`, { tags: { name: 'history' } });
  } else if (dice < 0.85) {
    response = http.post(`${card}/spend`, JSON.stringify({ amount: 5, currency: 'EUR' }), params(key));
  } else if (dice < 0.95) {
    response = http.post(`${card}/top-ups`, JSON.stringify({ amount: 3, currency: 'EUR' }), params(key));
  } else {
    response = http.post(`${card}/top-ups`, JSON.stringify({ amount: 3, currency: 'EUR' }), params(`${data.run}-replay`));
  }
  check(response, { 'no server error or rate limit': (r) => r.status < 500 && r.status !== 429 });
}
