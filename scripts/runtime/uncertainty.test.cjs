const { test } = require('node:test');
const { assert, randomUUID, delay, company, order, request, terminal, movements } = require('./support.cjs');

test('RCI lenta y timeout posterior se concilian; 503/timeout previo no revierten dinero', async () => {
  assert.equal((await request('/v1/cuentas/20050000418/movimientos', null)).status, 400);
  const cases = [['9002', 40000], ['9004', 50000], ['9003', 60000], ['9005', 70000]];
  const created = [];
  for (const [bank, amount] of cases) {
    const body = order(bank, amount, '20050000418');
    const key = randomUUID();
    const reply = await request('/v1/transferencias', company, body, key);
    assert.equal(reply.status, 202);
    created.push({ bank, amount, body, key, id: reply.body.id });
  }
  const accepted = await Promise.all(created.slice(0, 2).map(item => terminal(item.id, company)));
  assert.ok(accepted.every(item => item.estado === 'COMPLETADA'));
  await delay(1200);
  for (const item of created.slice(2)) {
    const read = await request('/v1/transferencias/' + item.id, company);
    assert.equal(read.status, 200);
    assert.equal(read.body.estado, 'EN_PROCESO');
    const replay = await request('/v1/transferencias', company, item.body, item.key);
    assert.equal(replay.body.id, item.id);
  }
  const rows = await movements(company, '20050000418');
  assert.equal(rows.length, 8);
  assert.equal(rows.filter(row => row.tipo.startsWith('REVERSO')).length, 0);
  for (const item of created) {
    assert.equal(rows.filter(row => row.tipo === 'TRANSFERENCIA_ENVIADA' && row.valor === -item.amount).length, 1);
  }
});
