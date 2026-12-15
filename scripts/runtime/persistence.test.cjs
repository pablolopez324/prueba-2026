const { test } = require('node:test');
const { assert, fs, laura, company, request, rci, movements } = require('./support.cjs');

test('reiniciar banco y RCI conserva transferencia, referencia, idempotencia y libro', async () => {
  const saved = JSON.parse(fs.readFileSync(process.env.RUNTIME_STATE, 'utf8'));
  assert.equal((await request('/v1/transferencias/' + saved.id, null)).status, 400);
  assert.equal((await request('/v1/transferencias/' + saved.id, company)).status, 404);
  const before = await movements();
  const replay = await request('/v1/transferencias', laura, saved.body, saved.key);
  assert.equal(replay.status, 202);
  assert.equal(replay.body.id, saved.id);
  assert.equal(replay.body.estado, 'COMPLETADA');
  assert.deepEqual(await movements(), before);
  const ledger = before.filter(row => row.referencia === saved.reference);
  assert.equal(ledger.length, 2);
  assert.equal(ledger.reduce((sum, row) => sum + row.valor, 0), -10040);
  const external = await rci('GET', saved.reference);
  assert.equal(external.status, 200);
  assert.equal(external.body.estado, 'ACEPTADA');
});
