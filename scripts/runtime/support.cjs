const assert = require('node:assert/strict');
const fs = require('node:fs');
const https = require('node:https');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { setTimeout: delay } = require('node:timers/promises');

const laura = 'CC 1037654321';
const company = 'NIT 900123456-7';
function order(bank = '0051', amount = 10000, source = '10020003344') {
  return { cuenta_origen: source, banco_destino: bank, cuenta_destino: '4410098877',
    documento_destino: 'CC 52998123', valor: amount, descripcion: 'Prueba runtime aislada' };
}
async function request(route, document = laura, body, key = randomUUID()) {
  const headers = {};
  if (document !== null) headers['X-Cliente-Documento'] = document;
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
    headers['Idempotency-Key'] = key;
  }
  const response = await fetch(process.env.RUNTIME_BANK_URL + route, {
    method: body === undefined ? 'GET' : 'POST', headers,
    body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(5000)
  });
  return { status: response.status, body: await response.json() };
}
async function terminal(id, document = laura, timeout = 60000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    const reply = await request('/v1/transferencias/' + id, document);
    assert.equal(reply.status, 200);
    if (reply.body.estado !== 'EN_PROCESO') return reply.body;
    await delay(1200);
  }
  throw new Error('La transferencia no alcanzo estado terminal dentro del presupuesto.');
}
function rci(method, reference, body, authenticated = true, certificate = true) {
  return new Promise((resolve, reject) => {
    const req = https.request(process.env.RUNTIME_RCI_URL + '/v2/ordenes' +
      (reference ? '/' + reference : ''), {
      method,
      ...(certificate ? { pfx: fs.readFileSync(process.env.RCI_CLIENT_KEYSTORE),
        passphrase: process.env.RCI_STORE_PASSWORD } : {}),
      ca: fs.readFileSync(path.join(path.dirname(process.env.RCI_SERVER_KEYSTORE), 'server.cer')),
      headers: { 'Content-Type': 'application/json',
        ...(authenticated ? { 'X-Api-Key': process.env.RCI_API_KEY } : {}) },
      timeout: 5000
    }, response => {
      let data = '';
      response.setEncoding('utf8');
      response.on('data', chunk => { data += chunk; });
      response.on('end', () => resolve({ status: response.statusCode,
        body: data ? JSON.parse(data) : null }));
    });
    req.on('timeout', () => req.destroy(new Error('Timeout del verificador RCI.')));
    req.on('error', reject);
    req.end(body === undefined ? undefined : JSON.stringify(body));
  });
}
function dates() {
  const parts = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Bogota',
    year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(new Date());
  const get = type => parts.find(part => part.type === type).value;
  return `${get('year')}-${get('month')}-${get('day')}`;
}
async function movements(document = laura, account = '10020003344') {
  const day = dates();
  const reply = await request(`/v1/cuentas/${account}/movimientos?desde=${day}&hasta=${day}&tamano=200`,
    document);
  assert.equal(reply.status, 200);
  return reply.body.movimientos;
}
module.exports = { assert, fs, randomUUID, delay, laura, company, order, request, terminal, rci, movements };
