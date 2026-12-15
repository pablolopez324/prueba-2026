const { test } = require('node:test');
const { assert, fs, randomUUID, laura, company, order, request, terminal, movements } = require('./support.cjs');

test('registro real: identidad, replay concurrente, conflicto, consulta y libro', async () => {
  const missing = await request('/v1/cuentas/10020003344/movimientos', null);
  assert.equal(missing.status, 400);
  assert.deepEqual(Object.keys(missing.body).sort(), ['codigo', 'mensaje']);
  const body = order();
  const key = randomUUID();
  const replies = await Promise.all([request('/v1/transferencias', laura, body, key),
    request('/v1/transferencias', laura, body, key)]);
  assert.ok(replies.every(reply => reply.status === 202));
  const transfer = replies[0].body;
  assert.equal(replies[1].body.id, transfer.id);
  assert.equal(transfer.gmf, 40);
  assert.equal(transfer.cuenta_origen, '****3344');
  assert.equal(transfer.cuenta_destino, '****8877');
  assert.equal((await terminal(transfer.id)).estado, 'COMPLETADA');
  assert.equal((await request('/v1/transferencias/' + transfer.id, company)).status, 404);
  const conflict = await request('/v1/transferencias', laura, { ...body, valor: 10001 }, key);
  assert.equal(conflict.status, 409);
  assert.equal(conflict.body.codigo, 'IDEMPOTENCIA_CONFLICTO');
  const rows = await movements();
  assert.equal(rows.filter(row => row.tipo === 'TRANSFERENCIA_ENVIADA').length, 1);
  assert.equal(rows.filter(row => row.tipo === 'GMF').length, 1);
  const reference = rows.find(row => row.tipo === 'TRANSFERENCIA_ENVIADA').referencia;
  assert.match(reference, /^[A-Z0-9]{16}$/);
  fs.writeFileSync(process.env.RUNTIME_STATE, JSON.stringify({ id: transfer.id, key, body, reference }));
});

test('rechaza validacion, cuenta ajena/bloqueada, retenciones y limites sin crear libro', async () => {
  const scenarios = [
    [laura, { ...order(), valor: 1.5 }, 'VALIDACION'],
    [laura, { ...order(), descripcion: 'x'.repeat(61) }, 'VALIDACION'],
    [company, order(), 'CUENTA_AJENA'],
    ['CC 98543120', order('0051', 100, '10020011236'), 'CUENTA_NO_ACTIVA'],
    ['CC 71234987', order('0051', 800000, '10020007712'), 'FONDOS_INSUFICIENTES'],
    ['CC 43876210', order('0051', 10000001, '10020009105'), 'LIMITE_DIARIO'],
    [company, order('0051', 500000001, '20050000418'), 'LIMITE_DIARIO']
  ];
  for (const [document, body, code] of scenarios) {
    const reply = await request('/v1/transferencias', document, body);
    assert.equal(reply.body.codigo, code);
    assert.ok(reply.status >= 400 && reply.status < 500);
  }
  assert.equal((await movements()).length, 2);
});
