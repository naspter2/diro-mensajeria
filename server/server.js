const http = require('node:http');
const { createHash, timingSafeEqual } = require('node:crypto');
const { WebSocketServer, WebSocket } = require('ws');

const SILENCE_MS = 3000; // si quien habla deja de enviar audio, se libera el turno
const MAX_QUEUED_BYTES = 16 * 1024; // unos 3 s de audio: a un celular más atrasado se le saltan cuadros

const hash = (text) => createHash('sha256').update(text).digest();
const clean = (text) => (text || '').trim().slice(0, 30);

function createServer(teamKey) {
  if (!teamKey || teamKey.length < 12) throw new Error('TEAM_KEY debe tener al menos 12 caracteres');
  const keyHash = hash(teamKey);
  const channels = new Map(); // nombre -> { members: Map(ws -> usuario), speaker: ws, timer }

  const server = http.createServer((req, res) => res.end('ok'));
  const wss = new WebSocketServer({ noServer: true, maxPayload: 1024 });

  function authenticate(req) {
    try {
      const params = new URL(req.url, 'http://localhost').searchParams;
      const key = decodeURIComponent((req.headers.authorization || '').replace(/^Bearer /, ''));
      const user = { name: clean(params.get('name')), channel: clean(params.get('channel')).toLowerCase() };
      return timingSafeEqual(hash(key), keyHash) && user.name && user.channel ? user : null;
    } catch {
      return null;
    }
  }

  const send = (ws, message) => ws.send(JSON.stringify(message));

  function broadcast(channel, message, except) {
    for (const ws of channel.members.keys()) if (ws !== except) send(ws, message);
  }

  function endTurn(channel) {
    if (!channel.speaker) return;
    clearTimeout(channel.timer);
    channel.speaker = null;
    broadcast(channel, { t: 'end' });
  }

  function requestTurn(channel, ws) {
    if (channel.speaker && channel.speaker !== ws) {
      return send(ws, { t: 'busy', name: channel.members.get(channel.speaker) });
    }
    if (!channel.speaker) {
      channel.speaker = ws;
      channel.timer = setTimeout(endTurn, SILENCE_MS, channel);
      broadcast(channel, { t: 'start', name: channel.members.get(ws) }, ws);
    }
    send(ws, { t: 'granted' });
  }

  function relayAudio(channel, ws, frame) {
    if (channel.speaker !== ws) return;
    channel.timer.refresh();
    for (const other of channel.members.keys()) {
      if (other !== ws && other.readyState === WebSocket.OPEN && other.bufferedAmount < MAX_QUEUED_BYTES) {
        other.send(frame, { binary: true });
      }
    }
  }

  function join(ws, user) {
    let channel = channels.get(user.channel);
    if (!channel) channels.set(user.channel, (channel = { members: new Map(), speaker: null, timer: null }));
    const announce = () => broadcast(channel, { t: 'users', users: [...channel.members.values()] });

    channel.members.set(ws, user.name);
    announce();
    if (channel.speaker) send(ws, { t: 'start', name: channel.members.get(channel.speaker) });

    ws.alive = true;
    ws.on('pong', () => (ws.alive = true));
    ws.on('error', () => {}); // sin esto un mensaje inválido tumba el servidor; 'close' llega después
    ws.on('message', (data, isBinary) => {
      if (isBinary) return relayAudio(channel, ws, data);
      const text = data.toString();
      if (text === 'talk') requestTurn(channel, ws);
      if (text === 'end' && channel.speaker === ws) endTurn(channel);
    });
    ws.on('close', () => {
      channel.members.delete(ws);
      if (channel.speaker === ws) endTurn(channel);
      if (channel.members.size) announce();
      else channels.delete(user.channel);
    });
  }

  server.on('upgrade', (req, socket, head) => {
    const user = authenticate(req);
    if (user) return wss.handleUpgrade(req, socket, head, (ws) => join(ws, user));
    socket.on('error', () => {});
    socket.end('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\nContent-Length: 0\r\n\r\n');
  });

  const heartbeat = setInterval(() => {
    for (const ws of wss.clients) {
      if (!ws.alive) ws.terminate();
      ws.alive = false;
      ws.ping();
    }
  }, 30000);
  server.on('close', () => clearInterval(heartbeat));
  return server;
}

if (require.main === module) createServer(process.env.TEAM_KEY).listen(process.env.PORT || 8080);

module.exports = { createServer };
