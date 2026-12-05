import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';

const [accion, archivo] = process.argv.slice(2);
if (!['capturar', 'comparar'].includes(accion) || !archivo) {
  throw new Error('Uso: node scripts/verificar-respaldo-emulator.mjs capturar|comparar manifiesto.json');
}
const project = 'demo-olitrack-integration';
const firestore = 'http://127.0.0.1:8080';
const auth = 'http://127.0.0.1:9099';
const resources = [
  'usuarios', 'clientes', 'repartidores', 'vehiculos', 'productos',
  'pedidos', 'detallePedidos', 'entregasParciales', 'incidencias',
  'kardex', 'inventarioVehiculos', 'reservasStock', 'ventasLibres', 'cierresTurno',
];

async function json(url) {
  const response = await fetch(url, { headers: { authorization: 'Bearer owner' }, signal: AbortSignal.timeout(20000) });
  assert(response.ok, `Emulador local no respondió: ${response.status} ${url}`);
  return response.json();
}

async function collection(name) {
  const base = `${firestore}/v1/projects/${project}/databases/(default)/documents/${name}`;
  let token;
  const docs = [];
  do {
    const query = new URLSearchParams({ pageSize: '100' });
    if (token) query.set('pageToken', token);
    const page = await json(`${base}?${query}`);
    docs.push(...(page.documents ?? []).map(d => ({ id: d.name.split('/').at(-1), fields: d.fields ?? {} })));
    token = page.nextPageToken;
  } while (token);
  return docs.sort((a, b) => a.id.localeCompare(b.id));
}

function stable(value) {
  if (Array.isArray(value)) return value.map(stable);
  if (value && typeof value === 'object') return Object.fromEntries(
    Object.keys(value).sort().map(k => [k, stable(value[k])]),
  );
  return value;
}
const hash = data => createHash('sha256').update(JSON.stringify(stable(data))).digest('hex');
const data = Object.fromEntries(await Promise.all(resources.map(async name => [name, await collection(name)])));
const ids = Object.fromEntries(resources.map(name => [name, new Set(data[name].map(d => d.id))]));
const field = (doc, name) => doc.fields[name]?.stringValue;
function vincular(doc, atributo, destino, requerido = false) {
  const ref = field(doc, atributo);
  if (!ref && !requerido) return;
  assert(ids[destino].has(ref), `Referencia inválida: ${doc.id} → ${atributo} → ${destino}`);
}
for (const p of data.pedidos) {
  vincular(p, 'clienteId', 'clientes', true);
  vincular(p, 'repartidorId', 'repartidores');
}
for (const e of data.entregasParciales) {
  vincular(e, 'pedidoId', 'pedidos', true);
  vincular(e, 'repartidorId', 'repartidores', true);
  vincular(e, 'vehiculoId', 'vehiculos', true);
  vincular(e, 'reservaId', 'reservasStock', true);
  const reserva = data.reservasStock.find(r => r.id === field(e, 'reservaId'));
  assert.equal(field(reserva, 'pedidoId'), field(e, 'pedidoId'), 'Reserva vinculada a otro pedido.');
}
for (const d of data.detallePedidos) {
  vincular(d, 'pedidoId', 'pedidos', true);
  vincular(d, 'productoId', 'productos', true);
}
for (const i of data.incidencias) {
  vincular(i, 'pedidoId', 'pedidos');
  vincular(i, 'entregaParcialId', 'entregasParciales');
}
for (const m of data.kardex) {
  vincular(m, 'pedidoId', 'pedidos');
  vincular(m, 'entregaId', 'entregasParciales');
  vincular(m, 'vehiculoId', 'vehiculos');
  const entrega = data.entregasParciales.find(e => e.id === field(m, 'entregaId'));
  if (entrega && field(m, 'pedidoId')) assert.equal(field(entrega, 'pedidoId'), field(m, 'pedidoId'));
}
for (const cierre of data.cierresTurno) {
  vincular(cierre, 'repartidorId', 'repartidores', true);
  vincular(cierre, 'vehiculoId', 'vehiculos', true);
}
for (const v of data.ventasLibres) {
  vincular(v, 'repartidorId', 'repartidores', true);
  vincular(v, 'vehiculoId', 'vehiculos', true);
  vincular(v, 'productoId', 'productos', true);
}
for (const name of ['pedidos', 'entregasParciales', 'incidencias', 'kardex', 'cierresTurno']) {
  assert(data[name].length > 0, `Ejecuta el escenario de turno antes del respaldo: faltan documentos en ${name}`);
}
assert(data.entregasParciales.some(e => field(e, 'estado') === 'ENTREGADA'
  && data.pedidos.some(p => p.id === field(e, 'pedidoId') && field(p, 'metodoPago') === 'EFECTIVO')),
'No hay una entrega en efectivo confirmada.');
const cuentas = [];
let tokenAuth;
do {
  const query = new URLSearchParams({ maxResults: '1000' });
  if (tokenAuth) query.set('nextPageToken', tokenAuth);
  const page = await json(`${auth}/identitytoolkit.googleapis.com/v1/projects/${project}/accounts:batchGet?${query}`);
  cuentas.push(...(page.users ?? []).map(u => u.localId));
  tokenAuth = page.nextPageToken;
} while (tokenAuth);
cuentas.sort();
assert(cuentas.length > 0, 'El emulador de Auth no contiene cuentas ficticias.');
assert([...ids.usuarios].every(id => cuentas.includes(id)), 'Hay perfiles sin cuenta Auth restaurada.');
const manifiesto = {
  proyecto: project,
  auth: { cantidad: cuentas.length, sha256: hash(cuentas) },
  colecciones: Object.fromEntries(resources.map(name => [
    name, { cantidad: data[name].length, sha256: hash(data[name]) },
  ])),
};
if (accion === 'capturar') await writeFile(archivo, JSON.stringify(manifiesto, null, 2) + '\n', { flag: 'wx' });
else assert.deepEqual(manifiesto, JSON.parse(await readFile(archivo, 'utf8')), 'El respaldo no coincide con los datos importados.');
console.log(accion === 'capturar' ? 'Manifiesto generado: vínculos correctos.' : 'Restauración verificada: documentos, cuentas y vínculos coinciden.');
console.log(JSON.stringify({ auth: cuentas.length, ...Object.fromEntries(resources.map(n => [n, data[n].length])) }));
