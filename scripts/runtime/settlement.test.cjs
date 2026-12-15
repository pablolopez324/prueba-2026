const { test } = require('node:test');
const { assert, randomUUID, laura, order, request, terminal, rci, movements } = require('./support.cjs');

test('RCI real exige certificado y API key; deduplica referencia y permite consulta', async () => {
  const reference = 'TST' + randomUUID().replaceAll('-', '').slice(0, 13).toUpperCase();
  await assert.rejects(() => rci('GET', reference, undefined, true, false));
  assert.equal((await rci('GET', reference, undefined, false)).status, 401);
  assert.equal((await rci('GET', reference)).status, 404);
  const payload = { referencia: reference, banco_origen: '0047', cuenta_origen: '10020003344',
    banco_destino: '0051', cuenta_destino: '4410098877', documento_destino: 'CC 52998123', valor: 100 };
  const accepted = await rci('POST', null, payload);
  assert.equal(accepted.status, 200);
  assert.equal(accepted.body.estado, 'ACEPTADA');
  const duplicate = await rci('POST', null, payload);
  assert.equal(duplicate.status, 409);
  assert.equal(duplicate.body.codigo, 'REFERENCIA_DUPLICADA');
  assert.equal((await rci('GET', reference)).body.estado, 'ACEPTADA');
});

test('rechazo confirmado revierte valor y GMF una sola vez; 409 se reconcilia', async () => {
  assert.equal((await request('/v1/transferencias', null, order('9001'))).status, 400);
  const body = order('9001', 20000);
  const key = randomUUID();
  const reply = await request('/v1/transferencias', laura, body, key);
  assert.equal(reply.status, 202);
  const rejected = await terminal(reply.body.id);
  assert.equal(rejected.estado, 'RECHAZADA');
  assert.equal(rejected.motivo_rechazo, 'RECHAZADA_POR_RCI');
  const replay = await request('/v1/transferencias', laura, body, key);
  assert.equal(replay.body.id, rejected.id);
  assert.equal(replay.body.estado, 'RECHAZADA');
  const rows = await movements();
  const debit = rows.find(row => row.tipo === 'TRANSFERENCIA_ENVIADA' && row.valor === -20000);
  assert.ok(debit);
  const ledger = rows.filter(row => row.referencia === debit.referencia);
  assert.equal(ledger.length, 4);
  assert.equal(ledger.reduce((sum, row) => sum + row.valor, 0), 0);
  const duplicate = await request('/v1/transferencias', laura, order('9007', 30000));
  assert.equal(duplicate.status, 202);
  assert.equal((await terminal(duplicate.body.id)).estado, 'COMPLETADA');
});
