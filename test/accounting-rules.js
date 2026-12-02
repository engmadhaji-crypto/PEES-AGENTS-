const assert = require('assert');

function dateOnly(value) {
  if (value == null) return '';
  const s = String(value).trim();
  if (!s) return '';
  const match = s.match(/^(\d{4}-\d{2}-\d{2})/);
  return match ? match[1] : s;
}

function num(value) {
  if (value == null || String(value).trim() === '') return 0;
  const s = String(value).trim()
    .replace(/[٠-٩]/g, d => d.charCodeAt(0) - 1632)
    .replace(/[۰-۹]/g, d => d.charCodeAt(0) - 1776)
    .replace(/٫/g, '.')
    .replace(/[٬،]/g, '')
    .replace(/,/g, '');
  const n = Number(s);
  return Number.isFinite(n) ? n : 0;
}

assert.strictEqual(dateOnly('2026-03-18T20:15:00.000Z'), '2026-03-18');
assert.strictEqual(dateOnly(''), '');
assert.strictEqual(dateOnly(null), '');
assert.strictEqual(num('484,250'), 484250);
assert.strictEqual(num('484250.00'), 484250);
assert.strictEqual(num('٤٨٤٬٢٥٠٫٠٠'), 484250);
assert.notStrictEqual(num('484,250'), 48425000);
console.log('accounting-rules: dates and numeric parsing passed');
