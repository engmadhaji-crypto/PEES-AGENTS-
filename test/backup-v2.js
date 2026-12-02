'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const file = path.join(__dirname, '..', 'PESS-backup-2026-11-14.json');
const data = JSON.parse(fs.readFileSync(file, 'utf8'));
assert.equal(data.v, 2);
assert.ok(Array.isArray(data.customers) && data.customers.length > 0);
assert.ok(Array.isArray(data.contracts) && data.contracts.length > 0);
assert.ok(Array.isArray(data.ledger) && data.ledger.length > 0);
const customerIds = new Set(data.customers.map(x => x.id));
const contractIds = new Set(data.contracts.map(x => x.id));
for (const c of data.contracts) assert.ok(customerIds.has(c.customer_id), `orphan customer ${c.customer_id}`);
for (const p of data.ledger) assert.ok(contractIds.has(p.contract_id), `orphan contract ${p.contract_id}`);
console.log(`backup-v2: ${data.customers.length} customers, ${data.contracts.length} contracts, ${data.ledger.length} ledger rows passed`);
