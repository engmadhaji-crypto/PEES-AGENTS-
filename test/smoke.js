'use strict';
const assert = require('node:assert/strict');
const http = require('node:http');
const { spawn } = require('node:child_process');
const path = require('node:path');
const os = require('node:os');

const port = 3100;
const child = spawn(process.execPath, ['--no-warnings', 'server.js'], {
  cwd: path.join(__dirname, '..'),
  env: { ...process.env, PORT: String(port), PESS_DB: path.join(os.tmpdir(), `pess-smoke-${process.pid}.db`) },
  stdio: ['ignore', 'pipe', 'pipe']
});

function request(urlPath, options = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request(`http://127.0.0.1:${port}${urlPath}`, { method: options.method || 'GET', headers: options.headers || {} }, res => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', chunk => body += chunk);
      res.on('end', () => resolve({ status: res.statusCode, body }));
    });
    req.on('error', reject);
    if (options.body) req.write(options.body);
    req.end();
  });
}

(async () => {
  try {
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('server start timeout')), 5000);
      child.stdout.on('data', data => { if (String(data).includes('PESS server on')) { clearTimeout(timer); resolve(); } });
      child.once('error', reject);
    });
    const health = await request('/api/health');
    assert.equal(health.status, 200);
    assert.equal(JSON.parse(health.body).pess, 1);
    const root = await request('/');
    assert.equal(root.status, 200);
    assert.match(root.body, /<!DOCTYPE html>/i);
    assert.match(root.body, /PESS V27/);
    const manifest = await request('/manifest.json');
    assert.equal(manifest.status, 200);
    assert.equal(JSON.parse(manifest.body).short_name, 'PESS');
    const blocked = await request('/api/sql', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ sql: 'DELETE FROM clients' }) });
    assert.equal(blocked.status, 400);
    console.log('smoke: health, root, manifest and SQL guard passed');
  } finally {
    child.kill('SIGTERM');
  }
})().catch(err => { console.error(err); process.exitCode = 1; });
