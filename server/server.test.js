const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const { WebSocket } = require('ws');
const { createServer } = require('./server');

const KEY = 'clave-de-prueba-ñ';
let server;
let port;
const clients = [];

before(async () => {
  server = createServer(KEY);
  await new Promise((done) => server.listen(0, done));
  port = server.address().port;
});
after(() => {
  clients.forEach((ws) => ws.terminate());
  server.close();
});

async function connect(name, channel, key = KEY) {
  const query = new URLSearchParams({ name, channel });
  const ws = new WebSocket(`ws://localhost:${port}/?${query}`, {
    headers: { Authorization: `Bearer ${encodeURIComponent(key)}` },
  });
  clients.push(ws);
  const inbox = [];
  const waiting = [];
  ws.on('message', (data, isBinary) => {
    const message = isBinary ? data : JSON.parse(data);
    if (message.t === 'users') return (ws.users = message.users);
    waiting.length ? waiting.shift()(message) : inbox.push(message);
  });
  ws.next = () => (inbox.length ? Promise.resolve(inbox.shift()) : new Promise((r) => waiting.push(r)));
  ws.inbox = inbox;
  await new Promise((resolve, reject) => ws.on('open', resolve).on('error', reject));
  return ws;
}

test('exige una clave de equipo larga y rechaza la incorrecta', async () => {
  assert.throws(() => createServer('corta'));
  await assert.rejects(connect('Ana', 'general', 'otra-clave-cualquiera'), /401/);
  await assert.rejects(connect('', 'general'), /401/);
});

test('un solo hablante por canal y el audio no sale del canal', async () => {
  const ana = await connect('Ana', 'General');
  const luis = await connect('Luis', 'general ');
  const otro = await connect('Otro', 'bodega');

  ana.send('talk');
  assert.deepEqual(await ana.next(), { t: 'granted' });
  assert.deepEqual(await luis.next(), { t: 'start', name: 'Ana' });
  luis.send('talk');
  assert.deepEqual(await luis.next(), { t: 'busy', name: 'Ana' });

  luis.send(Buffer.from([9])); // audio sin turno: se descarta
  ana.send(Buffer.from([1, 2, 3]));
  assert.deepEqual(await luis.next(), Buffer.from([1, 2, 3]));

  const tarde = await connect('Tarde', 'general');
  assert.deepEqual(await tarde.next(), { t: 'start', name: 'Ana' });
  assert.deepEqual(tarde.users, ['Ana', 'Luis', 'Tarde']);

  ana.send('end');
  assert.deepEqual(await luis.next(), { t: 'end' });
  assert.deepEqual(await ana.next(), { t: 'end' });
  assert.equal(otro.inbox.length, 0);
});

test('el turno se libera si quien habla se cae, se queda mudo o manda basura', async () => {
  const luis = await connect('Luis', 'caidas');
  for (const fail of [(ws) => ws.terminate(), () => {}, (ws) => ws.send(Buffer.alloc(5000))]) {
    const ana = await connect('Ana', 'caidas');
    ana.on('error', () => {});
    ana.send('talk');
    assert.deepEqual(await luis.next(), { t: 'start', name: 'Ana' });
    fail(ana);
    assert.deepEqual(await luis.next(), { t: 'end' });
  }
});
