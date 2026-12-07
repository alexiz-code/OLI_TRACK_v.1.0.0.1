import { writeFile } from 'node:fs/promises';
import { randomBytes } from 'node:crypto';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const projectId = 'demo-olitrack-integration';
// Keep destructive reset endpoints fixed to the local demo emulators. These
// origins are intentionally not configurable, so the seed cannot target prod.
const authOrigin = 'http://127.0.0.1:9099';
const firestoreOrigin = 'http://127.0.0.1:8080';
const apiOrigin = 'http://127.0.0.1:8081/api';
const password = process.env.OLITRACK_TEST_PASSWORD ?? `E2E-${randomBytes(24).toString('base64url')}`;

if (password.length < 8) {
  throw new Error('OLITRACK_TEST_PASSWORD debe tener al menos 8 caracteres.');
}
async function request(url, { method = 'GET', token, body, headers = {} } = {}) {
  const response = await fetch(url, {
    method,
    headers: {
      ...(body === undefined ? {} : { 'content-type': 'application/json' }),
      ...(token ? { authorization: `Bearer ${token}` } : {}),
      ...headers,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const raw = await response.text();
  let data;
  try { data = raw ? JSON.parse(raw) : undefined; } catch { data = raw; }
  if (!response.ok) {
    throw new Error(`${method} ${url} → ${response.status}: ${typeof data === 'string' ? data : JSON.stringify(data)}`);
  }
  return data;
}

async function api(path, options) {
  return request(`${apiOrigin}${path}`, options);
}

async function signIn(email) {
  const result = await request(
    `${authOrigin}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-api-key`,
    { method: 'POST', body: { email, password, returnSecureToken: true } },
  );
  return result.idToken;
}

async function signUp(email, displayName) {
  return request(
    `${authOrigin}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-api-key`,
    { method: 'POST', body: { email, password, displayName, returnSecureToken: true } },
  );
}

function firestoreValue(value) {
  if (value === null) return { nullValue: null };
  if (typeof value === 'boolean') return { booleanValue: value };
  if (typeof value === 'number') return Number.isInteger(value)
    ? { integerValue: String(value) }
    : { doubleValue: value };
  if (typeof value === 'string') return { stringValue: value };
  if (Array.isArray(value)) return { arrayValue: { values: value.map(firestoreValue) } };
  if (typeof value === 'object') return {
    mapValue: { fields: Object.fromEntries(Object.entries(value).map(([key, item]) => [key, firestoreValue(item)])) },
  };
  throw new TypeError(`Tipo Firestore no soportado: ${typeof value}`);
}

async function writeEmulatorDocument(collection, id, fields) {
  const encodedFields = Object.fromEntries(Object.entries(fields).map(([key, value]) => [key, firestoreValue(value)]));
  const url = `${firestoreOrigin}/v1/projects/${projectId}/databases/(default)/documents/${collection}/${encodeURIComponent(id)}`;
  await request(url, {
    method: 'PATCH', headers: { authorization: 'Bearer owner' }, body: { fields: encodedFields },
  });
}

async function createUser(adminToken, { name, email, role }) {
  return api('/usuarios', {
    method: 'POST', token: adminToken,
    body: { nombre: name, email, password, telefono: '', rol: role },
  });
}

async function registerClient({ name, email, business, latitude, longitude }) {
  const user = await api('/auth/registro', {
    method: 'POST',
    body: { nombre: name, email, password, telefono: '', rol: 'CLIENTE' },
  });
  const token = await signIn(email);
  const profile = await api('/clientes', {
    method: 'POST', token,
    body: {
      usuarioId: user.id,
      nombreNegocio: business,
      direccion: `Local de prueba ${business}, Ayacucho`,
      referencia: 'Ubicación sintética de Emulator',
      ubicacion: { latitud: latitude, longitud: longitude },
    },
  });
  return { user, profile };
}

// Las dos operaciones de borrado apuntan de forma fija a localhost y al proyecto demo.
// Evitan dejar documentos ni cuentas de una ejecución anterior en el escenario E2E.
await request(`${authOrigin}/emulator/v1/projects/${projectId}/accounts`, { method: 'DELETE' });
await request(`${firestoreOrigin}/emulator/v1/projects/${projectId}/databases/(default)/documents`, { method: 'DELETE' });

const adminAuth = await signUp('admin@olitrack.test', 'Administrador E2E');
await writeEmulatorDocument('usuarios', adminAuth.localId, {
  nombre: 'Administrador E2E', email: 'admin@olitrack.test', telefono: '', rol: 'ADMINISTRADOR', activo: true,
});
const admin = { id: adminAuth.localId, email: 'admin@olitrack.test' };
const adminToken = adminAuth.idToken;
await api('/zonas', {
  method: 'POST', token: adminToken,
  body: { nombre: 'Zona San Juan Bautista E2E', distrito: 'San Juan Bautista', costoEnvio: 0, tiempoEstimadoMinutos: 30 },
});

const supervisor = await createUser(adminToken, {
  name: 'Supervisor E2E', email: 'supervisor@olitrack.test', role: 'SUPERVISOR',
});
const driverUsers = [];
for (let index = 1; index <= 2; index += 1) {
  driverUsers.push(await createUser(adminToken, {
    name: `Repartidor E2E ${index}`,
    email: `driver${index}@olitrack.test`,
    role: 'REPARTIDOR',
  }));
}
const client1 = await registerClient({
  name: 'Cliente E2E Uno', email: 'client1@olitrack.test', business: 'Bodega E2E Uno',
  latitude: -13.1588, longitude: -74.2239,
});
const client2 = await registerClient({
  name: 'Cliente E2E Dos', email: 'client2@olitrack.test', business: 'Bodega E2E Dos',
  latitude: -13.1640, longitude: -74.2180,
});

const drivers = [];
for (let index = 0; index < driverUsers.length; index += 1) {
  const number = index + 1;
  const driver = await api('/repartidores', {
    method: 'POST', token: adminToken, body: { usuarioId: driverUsers[index].id },
  });
  const vehicle = await api('/vehiculos', {
    method: 'POST', token: adminToken,
    body: {
      nombre: `Moto E2E ${number}`,
      placa: `E2E-${number}`,
      descripcion: `Motocicleta de prueba ${number}`,
      marca: 'E2E', modelo: 'Test', tipo: 'MOTOCICLETA', color: 'Azul', anio: 2025,
      capacidadMaximaKg: 20,
    },
  });
  await api(`/vehiculos/${vehicle.id}/repartidor`, {
    method: 'PUT', token: adminToken, body: { repartidorId: driver.id, motivo: 'Fixture sintético para E2E local' },
  });
  const driverToken = await signIn(driverUsers[index].email);
  await api('/repartidores/me/iniciar-sesion', { method: 'POST', token: driverToken, body: {} });
  await api(`/repartidores/${driver.id}/ubicacion`, {
    method: 'PUT', token: driverToken,
    body: {
      latitud: -13.1588 + (index * 0.001),
      longitud: -74.2239 + (index * 0.001),
    },
  });
  drivers.push({ userId: driverUsers[index].id, repartidorId: driver.id, vehiculoId: vehicle.id, email: driverUsers[index].email });
}

const product = await api('/productos', {
  method: 'POST', token: adminToken,
  body: {
    nombre: 'Bolsa E2E 5 kg',
    descripcion: 'Producto y peso sintéticos exclusivos de pruebas locales.',
    categoria: 'HIELO',
    precioUnitario: 10,
    unidadMedida: 'bolsa',
    pesoUnitarioKg: 0.25,
    // 50 units remain at the plant after loading 20/30 on the vehicles,
    // so the client catalog also shows the product available.
    stockInicial: 100,
  },
});

const cashSplitProduct = await api('/productos', {
  method: 'POST', token: adminToken,
  body: {
    nombre: 'Bolsa cobro E2E S/ 1.50',
    descripcion: 'Producto para verificar GPS y cobro parcial de pedidos en efectivo.',
    categoria: 'HIELO',
    precioUnitario: 1.50,
    unidadMedida: 'bolsa',
    pesoUnitarioKg: 0.25,
    stockInicial: 100,
  },
});

for (let index = 0; index < drivers.length; index += 1) {
  const quantity = [20, 30][index];
  await api(`/vehiculos/${drivers[index].vehiculoId}/stock/carga`, {
    method: 'POST', token: adminToken,
    body: {
      operacionId: `seed-emulator-${projectId}-moto-${index + 1}`,
      productos: [{ productoId: product.id, cantidad: quantity }],
      motivo: 'Inventario inicial sintético para E2E local',
    },
  });
  await api(`/vehiculos/${drivers[index].vehiculoId}/stock/carga`, {
    method: 'POST', token: adminToken,
    body: {
      operacionId: `seed-emulator-${projectId}-cash-moto-${index + 1}`,
      productos: [{ productoId: cashSplitProduct.id, cantidad: [11, 10][index] }],
      motivo: 'Inventario sintético para prueba de cobros parciales',
    },
  });
}

const seed = {
  projectId,
  testPassword: password,
  users: {
    admin: { id: admin.id, email: admin.email },
    supervisor: { id: supervisor.id, email: supervisor.email },
    clients: [client1, client2].map(({ user, profile }) => ({ id: user.id, clienteId: profile.id, email: user.email })),
    drivers,
  },
  product: { id: product.id, name: product.nombre, unitPrice: 10, weightKg: 0.25 },
  vehicleQuantities: [20, 30],
  cashSplitProduct: { id: cashSplitProduct.id, name: cashSplitProduct.nombre, unitPrice: 1.50, weightKg: 0.25 },
  cashSplitQuantities: [11, 10],
  expected: { requested: 50, assigned: 50, delivered: 50, grossRevenue: 500 },
};
const output = join(tmpdir(), 'olitrack-test-seed.json');
await writeFile(output, JSON.stringify(seed, null, 2), { mode: 0o600 });
console.log(`Emulator restablecido y preparado para ${projectId}. Fixture de prueba escrito en ${output}.`);
console.log('Roles: 1 administrador, 1 supervisor, 2 clientes, 2 repartidores; vehículos 20/30; total producto en motos 50.');
console.log('Peso sintético: 0.25 kg/bolsa. Precio: S/ 10.00/bolsa. Ingreso esperado para 50: S/ 500.00.');
