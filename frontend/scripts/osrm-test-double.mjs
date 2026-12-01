import { createServer } from 'node:http';

// Deterministic OSRM-shaped responses for local integration tests only.
// This server is not Cloud Run and must never be used to report real OSRM availability.
const server = createServer((request, response) => {
  response.setHeader('content-type', 'application/json');
  response.setHeader('access-control-allow-origin', '*');
  response.setHeader('access-control-allow-methods', 'GET, OPTIONS');
  if (request.method === 'OPTIONS') {
    response.writeHead(204).end();
    return;
  }
  const url = new URL(request.url ?? '/', 'http://127.0.0.1:5000');
  if (url.pathname.startsWith('/route/v1/driving/')) {
    response.end(JSON.stringify({
      code: 'Ok',
      routes: [{
        distance: 1200,
        duration: 300,
        geometry: { type: 'LineString', coordinates: [[-74.2239, -13.1588], [-74.2180, -13.1640]] },
      }],
    }));
    return;
  }
  if (url.pathname.startsWith('/table/v1/driving/')) {
    const count = Math.max(1, (url.pathname.split('/').at(-1)?.split(';').length ?? 2) - 1);
    response.end(JSON.stringify({
      code: 'Ok',
      durations: Array.from({ length: count }, (_, row) => [240 + row * 30]),
      distances: Array.from({ length: count }, (_, row) => [900 + row * 100]),
    }));
    return;
  }
  response.writeHead(404).end(JSON.stringify({ code: 'Error', message: 'No test-double route for this URL' }));
});

server.listen(5000, '127.0.0.1', () => {
  console.log('Local OSRM test double listening on 127.0.0.1:5000; not Cloud Run.');
});
