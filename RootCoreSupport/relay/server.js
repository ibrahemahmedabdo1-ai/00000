const http = require('http'), fs = require('fs'), crypto = require('crypto');
const { WebSocketServer } = require('ws');
const server = http.createServer((q, r) => {
  r.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
  r.end(fs.readFileSync(__dirname + '/viewer.html'));
});
const wss = new WebSocketServer({ server, maxPayload: 10 * 1024 * 1024 });
const rooms = new Map();
let attempts = 0;
setInterval(() => (attempts = 0), 60000);
wss.on('connection', (ws) => {
  let code, host = false, peer;
  const idle = setTimeout(() => ws.close(1008, 'انتهت المهلة'), 300000);
  ws.on('error', () => {});
  ws.on('message', (data, binary) => {
    if (binary) {
      if (host && ws.peer && ws.peer.bufferedAmount < 20e6) ws.peer.send(data);
      return;
    }
    let m; try { m = JSON.parse(data); } catch { return; }
    if (!m || code || ws.peer) return;
    if (m.type === 'host') {
      do code = String(crypto.randomInt(100000, 1000000)); while (rooms.has(code));
      host = true; ws.idle = idle; rooms.set(code, ws);
      ws.send(JSON.stringify({ type: 'code', code }));
    } else if (m.type === 'join') {
      // global limit: 20 guesses per minute
      if (++attempts > 20) return ws.close(1008, 'محاولات كثيرة');
      const h = rooms.get(String(m.code));
      if (!h) return ws.close(1008, 'رمز غير صحيح أو منتهي');
      rooms.delete(String(m.code));
      clearTimeout(idle); clearTimeout(h.idle);
      ws.peer = h; h.peer = ws;
      h.send('{"type":"joined"}'); ws.send('{"type":"joined"}');
    }
  });
  ws.on('close', () => {
    clearTimeout(idle);
    if (host) rooms.delete(code);
    if (ws.peer) ws.peer.close(1000, 'غادر الطرف الآخر');
  });
});
server.listen(process.env.PORT || 8080);
