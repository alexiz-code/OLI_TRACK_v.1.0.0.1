import { createServer } from 'node:http';

const calls = [];
let unavailable = false;

function shape(points) {
  let lat = 0;
  let lon = 0;
  let result = '';
  for (const point of points) {
    const y = Math.round(point.lat * 1e6);
    const x = Math.round(point.lon * 1e6);
    for (const delta of [y - lat, x - lon]) {
      let value = delta < 0 ? ~(delta << 1) : delta << 1;
      while (value >= 32) {
        result += String.fromCharCode((32 | (value & 31)) + 63);
        value >>= 5;
      }
      result += String.fromCharCode(value + 63);
    }
    [lat, lon] = [y, x];
  }
  return result;
}

createServer(async (req, res) => {
  const send = (code, body) => {
    res.writeHead(code, { 'content-type': 'application/json' });
    res.end(JSON.stringify(body));
  };
  try {
    if (req.url === '/__pruebas' && req.method === 'GET') return send(200, calls);
    if (req.url === '/__pruebas/abajo' && req.method === 'POST') { unavailable = true; return send(200, {}); }
    if (req.url === '/__pruebas/arriba' && req.method === 'POST') { unavailable = false; return send(200, {}); }
    if (unavailable) return send(503, { error: 'Indisponibilidad ficticia' });
    if (req.url === '/status') return send(200, { version: 'SIMULADO' });
    if (req.url !== '/route' || req.method !== 'POST') return send(404, {});
    let raw = '';
    for await (const chunk of req) raw += chunk;
    const request = JSON.parse(raw);
    const { locations, costing } = request;
    if (locations.length < 2 || !['motorcycle', 'auto'].includes(costing)) return send(400, {});
    calls.push(request);
    if (calls.length > 500) calls.shift();
    const legs = locations.slice(1).map((p, i) => ({ shape: shape([locations[i], p]), summary: { length: 2, time: 300 } }));
    return send(200, { trip: { legs, summary: { length: legs.length * 2, time: legs.length * 300 } } });
  } catch {
    return send(400, { error: 'Solicitud simulada inválida' });
  }
}).listen(8002, '127.0.0.1', () => process.stdout.write('Valhalla SIMULADO local en 127.0.0.1:8002\n'));
