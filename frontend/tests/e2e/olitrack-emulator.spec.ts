import { execFileSync } from 'node:child_process';
import { readFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';

type Seed = {
  testPassword: string;
  users: {
    admin: { id: string; email: string };
    supervisor: { id: string; email: string };
    clients: { id: string; clienteId: string; email: string }[];
    drivers: { userId: string; repartidorId: string; vehiculoId: string; email: string }[];
  };
  product: { id: string; unitPrice: number; weightKg: number };
  cashSplitProduct: { id: string; name: string; unitPrice: number; weightKg: number };
  cashSplitQuantities: number[];
  vehicleQuantities: number[];
};

const seedFile = process.env.OLITRACK_TEST_SEED_OUTPUT ?? join(tmpdir(), 'olitrack-test-seed.json');
const authOrigin = 'http://127.0.0.1:9099';
const apiOrigin = 'http://127.0.0.1:8081/api';
let seed: Seed;

test.beforeEach(async () => {
  execFileSync(process.execPath, ['scripts/seed-emulator.mjs'], { cwd: process.cwd(), stdio: 'inherit' });
  seed = JSON.parse(await readFile(seedFile, 'utf8')) as Seed;
});

async function login(page: Page, email: string) {
  await page.goto('/login');
  await page.getByLabel('Correo electrónico').fill(email);
  await page.getByLabel('Contraseña').fill(seed.testPassword);
  await page.getByRole('button', { name: 'Iniciar sesión' }).click();
  await expect(page).not.toHaveURL(/\/login$/);
}

async function expectNoHorizontalPageOverflow(page: Page) {
  const widths = await page.evaluate(() => ({
    viewport: window.innerWidth,
    content: document.documentElement.scrollWidth,
    offenders: [...document.body.querySelectorAll('*')]
      .map(element => ({ element: element.tagName + '.' + String((element as HTMLElement).className).slice(0, 100), right: Math.round(element.getBoundingClientRect().right), width: Math.round(element.getBoundingClientRect().width) }))
      .filter(item => item.right > window.innerWidth + 2 && item.width > 0)
      .sort((a, b) => b.right - a.right)
      .slice(0, 5),
  }));
  expect(widths.content, `Página desbordada: ${widths.content}px frente a ${widths.viewport}px; elementos: ${JSON.stringify(widths.offenders)}`).toBeLessThanOrEqual(widths.viewport);
}

async function signIn(request: APIRequestContext, email: string) {
  const response = await request.post(
    `${authOrigin}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-api-key`,
    { data: { email, password: seed.testPassword, returnSecureToken: true } },
  );
  if (!response.ok()) throw new Error(`Auth sign-in failed: ${response.status()} ${await response.text()}`);
  return (await response.json()).idToken as string;
}

async function apiGet(request: APIRequestContext, path: string, token: string) {
  const response = await request.get(`${apiOrigin}${path}`, { headers: { authorization: `Bearer ${token}` } });
  if (!response.ok()) throw new Error(`${path}: ${response.status()} ${await response.text()}`);
  return response.json();
}

async function firestoreCollection(request: APIRequestContext, name: string) {
  const response = await request.get(
    `http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/${name}?pageSize=100`,
    { headers: { authorization: 'Bearer owner' } },
  );
  if (!response.ok()) throw new Error(`Firestore collection ${name}: ${response.status()} ${await response.text()}`);
  return (await response.json()).documents ?? [];
}

async function createFiftyBagOrder(page: Page) {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/login');
  await page.getByLabel('Correo electrónico').fill(seed.users.clients[0].email);
  await page.getByLabel('Contraseña').fill(seed.testPassword);
  await page.getByRole('button', { name: 'Iniciar sesión' }).click();
  await expect(page.getByText('Cliente registrado')).toBeVisible();

  const productCard = page.locator('article').filter({ hasText: 'Bolsa E2E 5 kg' }).first();
  await expect(productCard.getByText('Disponible: 50')).toBeVisible();
  await productCard.getByRole('button', { name: 'Agregar al carrito' }).click();
  const increase = page.getByRole('button', { name: 'Aumentar cantidad de Bolsa E2E 5 kg' });
  for (let quantity = 1; quantity < 50; quantity += 1) await increase.click();
  await expect(page.locator('aside').getByText('50', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Completar pedido' }).click();
  await page.getByRole('button', { name: 'EFECTIVO', exact: true }).click();
  await page.getByRole('button', { name: 'Confirmar pedido', exact: true }).click();
  await expect(page.getByText('Mis pedidos', { exact: true })).toBeVisible();
  await expectNoHorizontalPageOverflow(page);
}

async function loadAdminOrder(request: APIRequestContext) {
  const adminToken = await signIn(request, seed.users.admin.email);
  let orders: any[] = [];
  for (let attempt = 0; attempt < 15; attempt += 1) {
    orders = await apiGet(request, '/pedidos', adminToken);
    if (orders.length === 1 && orders[0].entregasParciales?.length === 2) break;
    await new Promise(resolve => setTimeout(resolve, 1000));
  }
  expect(orders).toHaveLength(1);
  expect(orders[0].entregasParciales).toHaveLength(2);
  return { order: orders[0], adminToken };
}

test('pedido único de 50 bolsas en 20/30, reparto automático y reporte de S/ 500', async ({ page, browser, request }) => {
  test.setTimeout(180_000);
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const quantities = order.entregasParciales.map((delivery: any) => delivery.productos[0].cantidadAsignada).sort((a: number, b: number) => a - b);
  expect(quantities).toEqual([20, 30]);
  expect(order.total).toBe(500);
  expect(order.entregasParciales.reduce((sum: number, delivery: any) => sum + delivery.productos[0].cantidadAsignada, 0)).toBe(50);

  const ownerToken = await signIn(request, seed.users.clients[0].email);
  const ownerOrders = await apiGet(request, '/pedidos/mis-pedidos', ownerToken);
  expect(ownerOrders).toHaveLength(1);
  expect(ownerOrders[0].entregasParciales).toHaveLength(2);
  for (const delivery of order.entregasParciales) {
    const routeResponse = await request.get(`${apiOrigin}/rutas/entregas/${delivery.id}`, {
      headers: { authorization: `Bearer ${ownerToken}` },
    });
    expect(routeResponse.ok(), await routeResponse.text()).toBeTruthy();
    expect((await routeResponse.json()).repartidorId).toBe(delivery.repartidorId);
  }

  for (const delivery of order.entregasParciales) {
    const driver = seed.users.drivers.find(candidate => candidate.repartidorId === delivery.repartidorId);
    expect(driver, `No existe fixture para repartidor ${delivery.repartidorId}`).toBeTruthy();
    const driverIndex = seed.users.drivers.findIndex(candidate => candidate.repartidorId === delivery.repartidorId);
    expect(delivery.vehiculoId).toBe(driver!.vehiculoId);
    expect(delivery.productos[0].cantidadAsignada).toBe(seed.vehicleQuantities[driverIndex]);
    const driverPage = await browser.newPage({ permissions: ['geolocation'], geolocation: { latitude: -13.1588, longitude: -74.2239 } });
    await driverPage.setViewportSize({ width: 390, height: 844 });
    const driverToken = await signIn(request, driver!.email);
    await expect.poll(async () => {
      const assigned = await apiGet(request, '/pedidos/mis-entregas', driverToken);
      return assigned.some((pedido: any) => pedido.entregasParciales?.some((part: any) => part.id === delivery.id));
    }).toBeTruthy();
    await login(driverPage, driver!.email);
    await expectNoHorizontalPageOverflow(driverPage);
    await expect(driverPage.getByText(`Mi vehículo · Moto E2E ${driverIndex + 1}`, { exact: true })).toBeVisible();
    await expect(driverPage.getByText('Bolsa E2E 5 kg', { exact: true })).toBeVisible({ timeout: 15_000 });
    await expect(driverPage.getByText(new RegExp(`${delivery.productos[0].cantidadAsignada} asignadas`))).toBeVisible({ timeout: 15_000 });
    await expect(driverPage.getByText(new RegExp(`${delivery.productos[0].cantidadAsignada} unidades`))).toBeVisible();
    expect(delivery.estado).toBe('EN_CAMINO');
    await driverPage.getByRole('button', { name: 'Marcar llegada' }).click();
    await driverPage.getByRole('button', { name: 'Confirmar entrega' }).click();
    await expect.poll(async () => {
      const persisted = await apiGet(request, '/pedidos', adminToken);
      return persisted[0].entregasParciales.find((part: any) => part.id === delivery.id)?.estado;
    }).toBe('ENTREGADA');
    const confirmarOtraVez = () => request.patch(
      `${apiOrigin}/pedidos/${order.id}/entregas/${delivery.id}/confirmar`,
      { headers: { authorization: `Bearer ${driverToken}` } },
    );
    const confirmacionesRepetidas = await Promise.all([confirmarOtraVez(), confirmarOtraVez()]);
    for (const repeatedConfirm of confirmacionesRepetidas) {
      expect(repeatedConfirm.ok(), await repeatedConfirm.text()).toBeTruthy();
    }
    await driverPage.close();
  }

  const finalOrders = await apiGet(request, '/pedidos', adminToken);
  expect(finalOrders).toHaveLength(1);
  const finalOrder = finalOrders[0];
  expect(finalOrder.estado).toBe('ENTREGADO');
  expect(finalOrder.progresoProductos[0]).toMatchObject({ cantidadSolicitada: 50, cantidadAsignada: 50, cantidadEntregada: 50, cantidadPendiente: 0 });
  expect(finalOrder.entregasParciales.every((delivery: any) => delivery.estado === 'ENTREGADA')).toBeTruthy();

  const dashboard = await apiGet(request, '/reportes/dashboard', adminToken);
  expect(dashboard).toMatchObject({ pedidosTotales: 1, pedidosEntregados: 1, ingresosTotales: 500 });
  const dailySales = await apiGet(request, '/reportes/ventas-por-dia', adminToken);
  expect(dailySales.reduce((sum: number, day: any) => sum + day.pedidos, 0)).toBe(1);
  expect(dailySales.reduce((sum: number, day: any) => sum + day.entregados, 0)).toBe(1);
  expect(dailySales.reduce((sum: number, day: any) => sum + day.ingresos, 0)).toBe(500);
  const revenuesByDriver = await apiGet(request, '/reportes/ingresos-diarios-repartidor', adminToken);
  expect(revenuesByDriver.reduce((sum: number, row: any) => sum + row.ingresosPedidos, 0)).toBe(500);
  expect(revenuesByDriver.map((row: any) => row.ingresosPedidos).filter((amount: number) => amount > 0)
    .sort((a: number, b: number) => a - b)).toEqual([200, 300]);
  expect(revenuesByDriver.reduce((sum: number, row: any) => sum + row.entregasParciales, 0)).toBe(2);

  for (let index = 0; index < seed.users.drivers.length; index += 1) {
    const vehicle = seed.users.drivers[index].vehiculoId;
    const stocks = await apiGet(request, `/vehiculos/${vehicle}/stock`, adminToken);
    const productStock = stocks.find((stock: any) => stock.productoId === seed.product.id);
    expect(productStock.reservado).toBe(0);
    expect(productStock.entregado).toBe(seed.vehicleQuantities[index]);
  }

  const reservations = (await firestoreCollection(request, 'reservasStock'))
    .filter((document: any) => document.fields.pedidoId?.stringValue === order.id);
  expect(reservations).toHaveLength(2);
  expect(new Set(reservations.map((reservation: any) => reservation.name)).size).toBe(2);
  expect(reservations.every((reservation: any) => reservation.fields.estado.stringValue === 'ENTREGADA')).toBeTruthy();
  for (const delivery of finalOrder.entregasParciales) {
    const reservation = reservations.find((item: any) => item.name.endsWith(`/${delivery.reservaId}`));
    expect(reservation).toBeTruthy();
    expect(reservation.fields.vehiculoId.stringValue).toBe(delivery.vehiculoId);
    expect(Number(reservation.fields.cantidades.mapValue.fields[seed.product.id].integerValue))
      .toBe(delivery.productos[0].cantidadAsignada);
  }
  const vehicleMoves = await firestoreCollection(request, 'movimientosInventarioVehiculos');
  const deliveryIds = new Set(order.entregasParciales.map((delivery: any) => delivery.id));
  const deliveryMoves = vehicleMoves.filter((move: any) => move.fields.tipoMovimiento.stringValue === 'ENTREGA_PEDIDO'
    && [...deliveryIds].some(id => move.fields.operacionId.stringValue.startsWith(`${id}_entrega_`)));
  expect(deliveryMoves).toHaveLength(2);
  expect(deliveryMoves.reduce((sum: number, move: any) => sum + Number(move.fields.cantidad.integerValue), 0)).toBe(50);
  const kardexMoves = await firestoreCollection(request, 'kardex');
  const orderKardex = kardexMoves.filter((move: any) => move.fields.pedidoId?.stringValue === order.id);
  expect(orderKardex.filter((move: any) => move.fields.tipoMovimiento?.stringValue === 'RESERVA')).toHaveLength(2);
  expect(orderKardex.filter((move: any) => move.fields.tipoMovimiento?.stringValue === 'SALIDA')).toHaveLength(2);
  expect(orderKardex.filter((move: any) => move.fields.tipoMovimiento?.stringValue === 'RESERVA')
    .map((move: any) => Number(move.fields.cantidad.integerValue)).sort((a: number, b: number) => a - b)).toEqual([20, 30]);
  expect(orderKardex.filter((move: any) => move.fields.tipoMovimiento?.stringValue === 'SALIDA')
    .map((move: any) => Number(move.fields.cantidad.integerValue)).sort((a: number, b: number) => a - b)).toEqual([20, 30]);
  const plantStock = await apiGet(request, `/inventario/producto/${seed.product.id}`, adminToken);
  expect(plantStock.stockActual).toBe(50);
  const kardex = await apiGet(request, `/inventario/producto/${seed.product.id}/kardex`, adminToken);
  expect(kardex.filter((movement: any) => movement.tipoMovimiento === 'SALIDA'
      && movement.motivo?.startsWith('ENTREGA PARCIAL'))
    .reduce((sum: number, movement: any) => sum + movement.cantidad, 0)).toBe(50);

  const adminPage = await browser.newPage();
  await adminPage.setViewportSize({ width: 390, height: 844 });
  await login(adminPage, seed.users.admin.email);
  await expectNoHorizontalPageOverflow(adminPage);
  await adminPage.setViewportSize({ width: 1365, height: 900 });
  await expectNoHorizontalPageOverflow(adminPage);
  await adminPage.getByRole('button', { name: 'Pedidos' }).click();
  await expect(adminPage.getByText('Moto E2E 1', { exact: false }).first()).toBeVisible();
  await expect(adminPage.getByText('Moto E2E 2', { exact: false }).first()).toBeVisible();
  await adminPage.getByRole('button', { name: 'Reportes' }).click();
  await expect(adminPage.getByText('Pedidos totales', { exact: true })).toBeVisible();
  await expect(adminPage.getByText('S/. 500.00', { exact: true }).first()).toBeVisible();
  await adminPage.close();

  const supervisorPage = await browser.newPage();
  await supervisorPage.setViewportSize({ width: 390, height: 844 });
  await login(supervisorPage, seed.users.supervisor.email);
  await expectNoHorizontalPageOverflow(supervisorPage);
  await expect(supervisorPage.getByText('Bandeja de Despacho y Supervisión')).toBeVisible();
  await expect(supervisorPage.getByText(/Reparto compartido · 2 motos/)).toBeVisible();
  await expect(supervisorPage.getByText('Moto E2E 1', { exact: false }).first()).toBeVisible();
  await expect(supervisorPage.getByText('Moto E2E 2', { exact: false }).first()).toBeVisible();
  await supervisorPage.close();
});

test('administrador y supervisor crean pedidos rápidos con asignación automática y sin endpoints manuales', async ({ request }) => {
  for (const user of [seed.users.admin, seed.users.supervisor]) {
    const token = await signIn(request, user.email);
    const response = await request.post(`${apiOrigin}/pedidos/rapido/${seed.users.clients[0].clienteId}`, {
      headers: { authorization: `Bearer ${token}` },
      data: {
        direccionEntrega: `Pedido ${user.email}, Ayacucho`,
        ubicacionEntrega: { latitud: -13.1588, longitud: -74.2239 },
        metodoPago: 'EFECTIVO',
        productos: [{ productoId: seed.product.id, cantidad: 2 }],
      },
    });
    expect(response.status(), await response.text()).toBe(201);
    const created = await response.json();
    expect(created.estadoAsignacion).toBeTruthy();
    expect(created.modalidadReparto === 'MULTIPLE' || created.repartidorId || created.entregasParciales?.length).toBeTruthy();
    const manualAssign = await request.patch(`${apiOrigin}/pedidos/${created.id}/repartidor`, {
      headers: { authorization: `Bearer ${token}` }, data: { repartidorId: seed.users.drivers[0].repartidorId },
    });
    expect([404, 405]).toContain(manualAssign.status());
  }
});

test('confirmar un pedido individual libera la referencia activa y permite asignar el siguiente al mismo repartidor', async ({ request }) => {
  test.setTimeout(90_000);
  const adminToken = await signIn(request, seed.users.admin.email);
  const clientToken = await signIn(request, seed.users.clients[0].email);
  const crearPedido = () => request.post(`${apiOrigin}/pedidos`, {
    headers: { authorization: `Bearer ${clientToken}` },
    data: {
      direccionEntrega: 'Bodega de prueba, Ayacucho',
      ubicacionEntrega: { latitud: -13.1588, longitud: -74.2239 },
      metodoPago: 'EFECTIVO',
      productos: [{ productoId: seed.product.id, cantidad: 2 }],
    },
  });

  const primeraRespuesta = await crearPedido();
  expect(primeraRespuesta.ok(), await primeraRespuesta.text()).toBeTruthy();
  const primeraCreada = await primeraRespuesta.json();
  let primera: any;
  await expect.poll(async () => {
    const pedidos = await apiGet(request, '/pedidos', adminToken);
    primera = pedidos.find((pedido: any) => pedido.id === primeraCreada.id);
    return primera?.estado === 'EN_CAMINO' ? primera.repartidorId : null;
  }, { timeout: 20_000, intervals: [100, 250, 500, 1000] }).toBeTruthy();
  primera = (await apiGet(request, '/pedidos', adminToken)).find((pedido: any) => pedido.id === primeraCreada.id);
  const repartidor = seed.users.drivers.find(driver => driver.repartidorId === primera.repartidorId)!;
  const conductorAlterno = seed.users.drivers.find(driver => driver.repartidorId !== repartidor.repartidorId)!;
  const bloqueoAlterno = await request.patch(`${apiOrigin}/vehiculos/${conductorAlterno.vehiculoId}/estado`, {
    headers: { authorization: `Bearer ${adminToken}` },
    data: { estadoOperativo: 'MANTENIMIENTO', motivo: 'Aislar el repartidor de regresión del escenario' },
  });
  expect(bloqueoAlterno.ok(), await bloqueoAlterno.text()).toBeTruthy();

  const driverToken = await signIn(request, repartidor.email);
  const llegada = await request.patch(`${apiOrigin}/pedidos/${primera.id}/llegada`, {
    headers: { authorization: `Bearer ${driverToken}` },
  });
  expect(llegada.ok(), await llegada.text()).toBeTruthy();
  const confirmar = await request.patch(`${apiOrigin}/pedidos/${primera.id}/estado`, {
    headers: { authorization: `Bearer ${driverToken}` },
    data: { estado: 'ENTREGADO' },
  });
  expect(confirmar.ok(), await confirmar.text()).toBeTruthy();
  await expect.poll(async () => {
    const response = await request.get(`http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/repartidores/${repartidor.repartidorId}`,
      { headers: { authorization: 'Bearer owner' } });
    if (!response.ok()) return 'ERROR';
    return (await response.json()).fields?.entregaActivaId?.stringValue ?? null;
  }, { timeout: 10_000, intervals: [100, 250, 500] }).toBeNull();

  const segundaRespuesta = await crearPedido();
  expect(segundaRespuesta.ok(), await segundaRespuesta.text()).toBeTruthy();
  const segundaCreada = await segundaRespuesta.json();
  await expect.poll(async () => {
    const pedidos = await apiGet(request, '/pedidos', adminToken);
    const segunda = pedidos.find((pedido: any) => pedido.id === segundaCreada.id);
    return segunda?.repartidorId === repartidor.repartidorId && segunda?.estado === 'EN_CAMINO';
  }, { timeout: 20_000, intervals: [100, 250, 500, 1000] }).toBeTruthy();

  const driverOrders = await apiGet(request, '/pedidos/mis-entregas', driverToken);
  expect(driverOrders.some((pedido: any) => pedido.id === segundaCreada.id)).toBeTruthy();
  expect(driverOrders.find((pedido: any) => pedido.id === segundaCreada.id)?.repartidorId)
    .toBe(repartidor.repartidorId);
  const finalOrders = await apiGet(request, '/pedidos', adminToken);
  const segunda = finalOrders.find((pedido: any) => pedido.id === segundaCreada.id);
  expect(segunda.repartidorId).toBe(repartidor.repartidorId);
  expect(segunda.estado).toBe('EN_CAMINO');
});

test('cola individual con Valhalla asigna el segundo pedido mientras OSRM está fuera de servicio', async ({ request }) => {
  test.skip(process.env.OLITRACK_VALHALLA_E2E !== '1', 'Requiere backend VALHALLA y simulador local configurado para esta regresión.');
  test.setTimeout(90_000);
  const adminToken = await signIn(request, seed.users.admin.email);
  const clientToken = await signIn(request, seed.users.clients[0].email);
  const createOrder = () => request.post(`${apiOrigin}/pedidos`, {
    headers: { authorization: `Bearer ${clientToken}` },
    data: {
      direccionEntrega: 'Bodega con cola Valhalla, Ayacucho',
      ubicacionEntrega: { latitud: -13.1588, longitud: -74.2239 },
      metodoPago: 'EFECTIVO',
      productos: [{ productoId: seed.product.id, cantidad: 2 }],
    },
  });

  const firstResponse = await createOrder();
  expect(firstResponse.ok(), await firstResponse.text()).toBeTruthy();
  const firstCreated = await firstResponse.json();
  let first: any;
  await expect.poll(async () => {
    const orders = await apiGet(request, '/pedidos', adminToken);
    first = orders.find((item: any) => item.id === firstCreated.id);
    return first?.estado === 'EN_CAMINO' ? first.id : null;
  }, { timeout: 20_000, intervals: [100, 250, 500, 1000] }).toBeTruthy();
  first = (await apiGet(request, '/pedidos', adminToken)).find((item: any) => item.id === firstCreated.id);
  const driver = seed.users.drivers.find(item => item.repartidorId === first.repartidorId)!;
  const alternate = seed.users.drivers.find(item => item.repartidorId !== driver.repartidorId)!;
  const disableAlternate = await request.patch(`${apiOrigin}/vehiculos/${alternate.vehiculoId}/estado`, {
    headers: { authorization: `Bearer ${adminToken}` },
    data: { estadoOperativo: 'MANTENIMIENTO', motivo: 'Aislar regresión de cola Valhalla' },
  });
  expect(disableAlternate.ok(), await disableAlternate.text()).toBeTruthy();

  const secondResponse = await createOrder();
  expect(secondResponse.ok(), await secondResponse.text()).toBeTruthy();
  const secondCreated = await secondResponse.json();
  let second: any;
  await expect.poll(async () => {
    const orders = await apiGet(request, '/pedidos', adminToken);
    second = orders.find((item: any) => item.id === secondCreated.id);
    return second?.entregasParciales?.some((part: any) =>
      part.repartidorId === driver.repartidorId && part.estado === 'ASIGNADA') ?? false;
  }, { timeout: 20_000, intervals: [100, 250, 500, 1000] })
    .toBeTruthy();
  second = (await apiGet(request, '/pedidos', adminToken)).find((item: any) => item.id === secondCreated.id);
  const queued = second.entregasParciales.find((part: any) => part.repartidorId === driver.repartidorId);
  expect(queued.estado).toBe('ASIGNADA');
  expect(second.estadoAsignacion).toBe('ASIGNADO');
  const driverDoc = await request.get(
    `http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/repartidores/${driver.repartidorId}`,
    { headers: { authorization: 'Bearer owner' } },
  );
  expect(driverDoc.ok(), await driverDoc.text()).toBeTruthy();
  expect((await driverDoc.json()).fields.entregaActivaId.stringValue).toBe(first.id);
});

test('pedido en efectivo 21 unidades muestra GPS y cobro de cada moto, sin acceso a la ruta ajena', async ({ page, browser, request }) => {
  const clientToken = await signIn(request, seed.users.clients[0].email);
  const created = await request.post(`${apiOrigin}/pedidos`, {
    headers: { authorization: `Bearer ${clientToken}` },
    data: {
      direccionEntrega: 'Bodega E2E Uno, Ayacucho',
      ubicacionEntrega: { latitud: -13.1588, longitud: -74.2239 },
      metodoPago: 'EFECTIVO',
      productos: [{ productoId: seed.cashSplitProduct.id, cantidad: 21 }],
    },
  });
  expect(created.ok(), await created.text()).toBeTruthy();
  const adminToken = await signIn(request, seed.users.admin.email);
  let orders: any[] = [];
  for (let attempt = 0; attempt < 15; attempt += 1) {
    orders = await apiGet(request, '/pedidos', adminToken);
    if (orders.length === 1 && orders[0].entregasParciales?.length === 2) break;
    await new Promise(resolve => setTimeout(resolve, 1000));
  }
  expect(orders).toHaveLength(1);
  const order = orders[0];
  expect(order.total).toBe(31.50);
  expect(order.entregasParciales.map((part: any) => part.productos[0].cantidadAsignada).sort((a: number, b: number) => a - b))
    .toEqual([10, 11]);

  const amounts: number[] = [];
  for (const delivery of order.entregasParciales) {
    const driver = seed.users.drivers.find(candidate => candidate.repartidorId === delivery.repartidorId)!;
    const token = await signIn(request, driver.email);
    const ownOrders = await apiGet(request, '/pedidos/mis-entregas', token);
    expect(ownOrders).toHaveLength(1);
    expect(ownOrders[0].entregasParciales).toHaveLength(1);
    const ownDelivery = ownOrders[0].entregasParciales[0];
    expect(ownDelivery.id).toBe(delivery.id);
    expect(ownDelivery.ubicacionRepartidor).toMatchObject({ latitud: expect.any(Number), longitud: expect.any(Number) });
    expect(ownDelivery.estadoCobro).toBe('POR_COBRAR');
    amounts.push(ownDelivery.montoACobrar);
    const ownRoute = await request.get(`${apiOrigin}/rutas/entregas/${delivery.id}`, {
      headers: { authorization: `Bearer ${token}` },
    });
    expect(ownRoute.ok(), await ownRoute.text()).toBeTruthy();

    const driverPage = await browser.newPage({ permissions: ['geolocation'], geolocation: { latitude: -13.1588, longitude: -74.2239 } });
    const pageRoute = driverPage.waitForResponse(response => response.url().includes(`/rutas/entregas/${delivery.id}`));
    await login(driverPage, driver.email);
    await pageRoute;
    await expect(driverPage.getByText('A cobrar por tu entrega:')).toBeVisible();
    await expect(driverPage.getByText(`S/. ${ownDelivery.montoACobrar.toFixed(2)}`)).toBeVisible();
    await expect(driverPage.getByText(/falta una ubicación GPS reciente/i)).toHaveCount(0);
    await driverPage.close();
  }
  expect(amounts.sort((a, b) => a - b)).toEqual([15, 16.5]);

  const first = order.entregasParciales[0];
  const other = order.entregasParciales[1];
  const otherDriver = seed.users.drivers.find(candidate => candidate.repartidorId === other.repartidorId)!;
  const otherToken = await signIn(request, otherDriver.email);
  const forbidden = await request.get(`${apiOrigin}/rutas/entregas/${first.id}`, {
    headers: { authorization: `Bearer ${otherToken}` },
  });
  expect(forbidden.status()).toBe(403);
  const adminOrders = await apiGet(request, '/pedidos', adminToken);
  expect(adminOrders).toHaveLength(1);
  expect(adminOrders[0].total).toBe(31.50);
});

test('incidencia mecánica cierra el intento, reasigna el saldo y tolera envíos duplicados', async ({ page, request }) => {
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const failedDelivery = order.entregasParciales[0];
  const failedDriver = seed.users.drivers.find(driver => driver.repartidorId === failedDelivery.repartidorId)!;
  const otherDelivery = order.entregasParciales.find((delivery: any) => delivery.repartidorId !== failedDelivery.repartidorId)!;
  const otherDriver = seed.users.drivers.find(driver => driver.repartidorId === otherDelivery.repartidorId)!;
  const failedQuantity = failedDelivery.productos.reduce((sum: number, line: any) =>
    sum + line.cantidadAsignada - line.cantidadEntregada, 0);

  const client2Token = await signIn(request, seed.users.clients[1].email);
  const privateOrder = await request.get(`${apiOrigin}/pedidos/${order.id}`, { headers: { authorization: `Bearer ${client2Token}` } });
  expect([403, 404]).toContain(privateOrder.status());
  const privateRoute = await request.get(`${apiOrigin}/rutas/entregas/${order.entregasParciales[0].id}`, {
    headers: { authorization: `Bearer ${client2Token}` },
  });
  expect(privateRoute.status()).toBe(403);
  const client2Orders = await apiGet(request, '/pedidos/mis-pedidos', client2Token);
  expect(client2Orders).toHaveLength(0);

  const replacementStock = (await apiGet(request, `/vehiculos/${otherDelivery.vehiculoId}/stock`, adminToken))
    .find((stock: any) => stock.productoId === seed.product.id);
  const sourceStockBefore = (await apiGet(request, `/vehiculos/${failedDelivery.vehiculoId}/stock`, adminToken))
    .find((stock: any) => stock.productoId === seed.product.id);
  const stockDoc = `${otherDelivery.vehiculoId}_${seed.product.id}`;
  await request.patch(`http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/inventarioVehiculos/${stockDoc}?updateMask.fieldPaths=cargado`, {
    headers: { authorization: 'Bearer owner' },
    data: { fields: { cargado: { integerValue: String(replacementStock.cargado + failedQuantity) } } },
  });

  await login(page, failedDriver.email);
  expect(failedDelivery.estado).toBe('EN_CAMINO');

  const otherDriverToken = await signIn(request, otherDriver.email);
  const unauthorizedConfirm = await request.patch(
    `${apiOrigin}/pedidos/${order.id}/entregas/${failedDelivery.id}/confirmar`,
    { headers: { authorization: `Bearer ${otherDriverToken}` } },
  );
  expect(unauthorizedConfirm.status(), await unauthorizedConfirm.text()).toBe(403);

  await page.getByRole('button', { name: 'Reportar incidencia' }).click();
  await page.getByPlaceholder(/Describe brevemente/).fill('Producto con daño visible durante la entrega de prueba.');
  await page.getByLabel('Tipo de incidencia').selectOption({ index: 0 });
  const closeResponsePromise = page.waitForResponse(response =>
    response.request().method() === 'PATCH'
    && response.url().includes(`/pedidos/${order.id}/entregas/${failedDelivery.id}/fallida`));
  await page.getByRole('button', { name: 'Enviar reporte' }).click();
  const closeResponse = await closeResponsePromise;
  expect(closeResponse.status(), await closeResponse.text()).toBe(200);
  const closeResult = await closeResponse.json();
  expect(closeResult.entregasParciales?.some((delivery: any) =>
    delivery.id !== failedDelivery.id && delivery.id !== otherDelivery.id
      && delivery.repartidorId === otherDelivery.repartidorId)).toBeTruthy();
  await expect.poll(async () => {
    const current = await apiGet(request, `/pedidos/${order.id}`, adminToken);
    return current.entregasParciales.find((delivery: any) => delivery.id === failedDelivery.id)?.estado;
  }).toBe('RESUELTA');

  const incidences = await apiGet(request, `/incidencias/pedido/${order.id}`, adminToken);
  const incident = incidences.find((incidence: any) => incidence.descripcion.includes('daño visible'));
  const sourceStock = (await apiGet(request, `/vehiculos/${failedDelivery.vehiculoId}/stock`, adminToken))
    .find((stock: any) => stock.productoId === seed.product.id);
  expect(incident).toBeTruthy();
  expect(sourceStock.reservado).toBe(0);
  expect(sourceStock.cargado).toBe(sourceStockBefore.cargado);

  const after = await apiGet(request, `/pedidos/${order.id}`, adminToken);
  const replacementDiagnostic = await apiGet(request, `/pedidos/${order.id}/asignacion`, adminToken);
  const resolved = after.entregasParciales.find((delivery: any) => delivery.id === failedDelivery.id);
  expect(resolved.estado).toBe('RESUELTA');
  const replacement = after.entregasParciales.find((delivery: any) =>
    delivery.id !== failedDelivery.id && delivery.id !== otherDelivery.id && delivery.repartidorId === otherDelivery.repartidorId);
  expect(replacement, JSON.stringify({ after, replacementDiagnostic })).toBeTruthy();
  expect(replacement.productos[0].cantidadAsignada).toBe(failedQuantity);
  expect(after.entregasParciales).toHaveLength(3);
  expect(after.estado).toBe('EN_CAMINO');

  const failedDriverToken = await signIn(request, failedDriver.email);
  const duplicateClose = () => request.patch(`${apiOrigin}/pedidos/${order.id}/entregas/${failedDelivery.id}/fallida`, {
    headers: { authorization: `Bearer ${failedDriverToken}` },
    data: { motivo: 'Reintento de la solicitud original', tipo: 'MECANICA', idempotencyKey: incident.id },
  });
  const duplicateResponses = await Promise.all([duplicateClose(), duplicateClose()]);
  for (const response of duplicateResponses) expect(response.status(), await response.text()).toBe(200);
  const afterDuplicate = await apiGet(request, `/pedidos/${order.id}`, adminToken);
  expect(afterDuplicate.entregasParciales).toHaveLength(3);
  const releaseKardex = (await apiGet(request, `/inventario/producto/${seed.product.id}/kardex`, adminToken))
    .filter((movement: any) => movement.entregaId === failedDelivery.id && movement.tipoMovimiento === 'LIBERACION_RESERVA');
  expect(releaseKardex).toHaveLength(1);
  const reserve = await request.get(`http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/reservasStock/${failedDelivery.reservaId}`,
    { headers: { authorization: 'Bearer owner' } });
  expect(reserve.ok()).toBeTruthy();
  expect((await reserve.json()).fields.estado.stringValue).toBe('LIBERADA_POR_INCIDENCIA');
});

test('incidencia por dirección incorrecta después de llegada cancela el pedido dividido y conserva solo el ingreso entregado', async ({ page, browser, request }) => {
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const entregada = order.entregasParciales[0];
  const cancelada = order.entregasParciales.find((delivery: any) => delivery.id !== entregada.id)!;
  const primerRepartidor = seed.users.drivers.find(driver => driver.repartidorId === entregada.repartidorId)!;
  const segundoRepartidor = seed.users.drivers.find(driver => driver.repartidorId === cancelada.repartidorId)!;

  await login(page, primerRepartidor.email);
  await page.getByRole('button', { name: 'Confirmar entrega' }).click();
  await expect.poll(async () => {
    const current = await apiGet(request, `/pedidos/${order.id}`, adminToken);
    return current.entregasParciales.find((delivery: any) => delivery.id === entregada.id)?.estado;
  }).toBe('ENTREGADA');

  const otherContext = await browser.newContext({ permissions: ['geolocation'], geolocation: { latitude: -13.1588, longitude: -74.2239 } });
  const otherPage = await otherContext.newPage();
  await login(otherPage, segundoRepartidor.email);
  await otherPage.getByRole('button', { name: 'Marcar llegada' }).click();
  await otherPage.getByRole('button', { name: 'Reportar incidencia' }).click();
  await otherPage.getByLabel('Tipo de incidencia').selectOption({ index: 5 });
  await expect(otherPage.getByText(/cancelará el pedido completo/i)).toBeVisible();
  await otherPage.getByPlaceholder(/Describe brevemente/).fill('La dirección indicada no existe.');
  await otherPage.getByRole('button', { name: 'Enviar reporte' }).click();

  await expect.poll(async () => (await apiGet(request, `/pedidos/${order.id}`, adminToken)).estado).toBe('CANCELADO');
  const cerrado = await apiGet(request, `/pedidos/${order.id}`, adminToken);
  expect(cerrado.entregasParciales.find((delivery: any) => delivery.id === entregada.id).estado).toBe('ENTREGADA');
  expect(cerrado.entregasParciales.find((delivery: any) => delivery.id === cancelada.id).estado).toBe('CANCELADA');
  const stockSinEntregar = (await apiGet(request, `/vehiculos/${cancelada.vehiculoId}/stock`, adminToken))
    .find((stock: any) => stock.productoId === seed.product.id);
  expect(stockSinEntregar.reservado).toBe(0);
  const income = await apiGet(request, '/reportes/ingresos-diarios-repartidor', adminToken);
  const row = income.find((item: any) => item.repartidorId === entregada.repartidorId);
  expect(row?.ingresosPedidos).toBeCloseTo(entregada.productos[0].cantidadAsignada * seed.product.unitPrice, 2);
  expect(cerrado.total).toBe(500);
  await otherContext.close();
});

test('una entrega ocupada queda en cola y sale automáticamente al liberar esa moto', async ({ page, request }) => {
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const current = order.entregasParciales[0];
  const driver = seed.users.drivers.find(candidate => candidate.repartidorId === current.repartidorId)!;
  await apiGet(request, `/vehiculos/${current.vehiculoId}/stock`, adminToken);
  const load = await request.post(`${apiOrigin}/vehiculos/${current.vehiculoId}/stock/carga`, {
    headers: { authorization: `Bearer ${adminToken}` },
    data: {
      operacionId: 'e2e-cola-stock-moto-01',
      productos: [{ productoId: seed.product.id, cantidad: 10 }],
      motivo: 'Stock adicional para verificar la cola local',
    },
  });
  expect(load.ok(), await load.text()).toBeTruthy();

  const clientToken = await signIn(request, seed.users.clients[1].email);
  const queuedResponse = await request.post(`${apiOrigin}/pedidos`, {
    headers: { authorization: `Bearer ${clientToken}` },
    data: {
      direccionEntrega: 'Bodega E2E Dos, Ayacucho',
      ubicacionEntrega: { latitud: -13.1640, longitud: -74.2180 },
      metodoPago: 'EFECTIVO',
      productos: [{ productoId: seed.product.id, cantidad: 10 }],
    },
  });
  expect(queuedResponse.ok(), await queuedResponse.text()).toBeTruthy();
  const queuedOrder = await queuedResponse.json();
  const queuedDelivery = queuedOrder.entregasParciales?.find((part: any) => part.repartidorId === current.repartidorId);
  const assignmentDiagnostic = await apiGet(request, `/pedidos/${queuedOrder.id}/asignacion`, adminToken);
  expect(queuedDelivery?.estado, JSON.stringify({ queuedOrder, assignmentDiagnostic })).toBe('ASIGNADA');

  const driverToken = await signIn(request, driver.email);
  const firstConfirm = await request.patch(
    `${apiOrigin}/pedidos/${order.id}/entregas/${current.id}/confirmar`,
    { headers: { authorization: `Bearer ${driverToken}` } },
  );
  expect(firstConfirm.ok(), await firstConfirm.text()).toBeTruthy();
  await expect.poll(async () => {
    const pedidos = await apiGet(request, '/pedidos', adminToken);
    const actualizada = pedidos.find((pedido: any) => pedido.id === queuedOrder.id);
    return actualizada?.entregasParciales?.find((part: any) => part.id === queuedDelivery.id)?.estado;
  }).toBe('EN_CAMINO');
});

test('formularios de contraseña y vistas públicas responden en móvil y escritorio', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/registro');
  await expect(page.getByLabel('Contraseña')).toBeVisible();
  await expect(page.getByRole('button', { name: /generar contraseña|sugerir contraseña/i })).toHaveCount(0);
  await expectNoHorizontalPageOverflow(page);
  await page.setViewportSize({ width: 1365, height: 900 });
  await expectNoHorizontalPageOverflow(page);

  await page.goto('/login');
  await expect(page.getByLabel('Correo electrónico')).toBeVisible();
  await expect(page.getByLabel('Contraseña')).toBeVisible();
  await page.setViewportSize({ width: 390, height: 844 });
  await expectNoHorizontalPageOverflow(page);
});

test('mechanical incidence without eligible replacement retains unassigned balance', async ({ page, request }) => {
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const source = order.entregasParciales[0];
  const other = order.entregasParciales[1];
  const sourceDriver = seed.users.drivers.find(driver => driver.repartidorId === source.repartidorId)!;
  const maintenance = await request.patch(
    `http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/vehiculos/${other.vehiculoId}?updateMask.fieldPaths=estadoOperativo`,
    { headers: { authorization: 'Bearer owner' }, data: { fields: { estadoOperativo: { stringValue: 'EN_MANTENIMIENTO' } } } },
  );
  expect(maintenance.ok(), await maintenance.text()).toBeTruthy();
  const before = (await apiGet(request, `/vehiculos/${source.vehiculoId}/stock`, adminToken))
    .find((item: any) => item.productoId === seed.product.id);
  const token = await signIn(request, sourceDriver.email);
  const response = await request.patch(`${apiOrigin}/pedidos/${order.id}/entregas/${source.id}/fallida`, {
    headers: { authorization: `Bearer ${token}` },
    data: { motivo: 'Mechanical failure; no eligible replacement', tipo: 'MECANICA', idempotencyKey: 'e2e-no-replacement-incident-01' },
  });
  expect(response.ok(), await response.text()).toBeTruthy();

  const current = await apiGet(request, `/pedidos/${order.id}`, adminToken);
  expect(current.entregasParciales).toHaveLength(2);
  expect(current.entregasParciales.find((item: any) => item.id === source.id)?.estado).toBe('RESUELTA');
  expect(current.entregasParciales.find((item: any) => item.id === other.id)?.estado).toBe('EN_CAMINO');
  expect(current.estado).toBe('EN_CAMINO');
  const after = (await apiGet(request, `/vehiculos/${source.vehiculoId}/stock`, adminToken))
    .find((item: any) => item.productoId === seed.product.id);
  expect(after.reservado).toBe(0);
  expect(after.cargado).toBe(before.cargado);
});

test('supervisor manages catalog, kardex, automatic orders, GPS and incidence reports', async ({ page, request }) => {
  test.setTimeout(60_000);
  const supervisorToken = await signIn(request, seed.users.supervisor.email);
  const clientToken = await signIn(request, seed.users.clients[0].email);
  const driverToken = await signIn(request, seed.users.drivers[0].email);

  const productsResponse = await request.get(`${apiOrigin}/productos/admin`, { headers: { authorization: `Bearer ${supervisorToken}` } });
  expect(productsResponse.status(), await productsResponse.text()).toBe(200);
  const inventoriesBefore = await apiGet(request, '/inventario', supervisorToken);
  const plantBefore = inventoriesBefore.find((item: any) => item.productoId === seed.product.id);
  expect(plantBefore).toBeTruthy();

  await login(page, seed.users.supervisor.email);
  for (const tab of ['Bandeja', 'Alertas', 'Mapa', 'Kardex', 'Reportes']) await expect(page.getByRole('button', { name: tab })).toBeVisible();
  await expect(page.getByRole('button', { name: /Veh/ })).toBeVisible();
  await page.getByRole('button', { name: /Cat/ }).click();
  const productRow = page.locator('tr').filter({ hasText: 'Bolsa E2E 5 kg' }).first();
  await expect(productRow).toBeVisible();
  await productRow.getByRole('button', { name: 'Registrar stock' }).click();
  await page.getByLabel('Cantidad de unidades').fill('3');
  await page.getByLabel('Motivo').fill('Supervisor E2E stock entry');
  await page.getByRole('button', { name: 'Registrar stock' }).last().click();
  await expect(page.getByLabel('Cantidad de unidades')).toHaveCount(0);

  const inventoriesAfterEntry = await apiGet(request, '/inventario', supervisorToken);
  const plantAfterEntry = inventoriesAfterEntry.find((item: any) => item.productoId === seed.product.id);
  expect(plantAfterEntry.stockActual).toBe(plantBefore.stockActual + 3);
  const entryKardex = await apiGet(request, `/inventario/kardex?productoId=${seed.product.id}&ubicacionTipo=ALMACEN_PRINCIPAL`, supervisorToken);
  expect(entryKardex.some((item: any) => item.tipoMovimiento === 'ENTRADA' && item.responsableId === seed.users.supervisor.id && item.motivo === 'Supervisor E2E stock entry')).toBeTruthy();

  const vehicleId = seed.users.drivers[0].vehiculoId;
  const vehicleStockBefore = await apiGet(request, '/vehiculos/' + vehicleId + '/stock', supervisorToken);
  await page.getByRole('button', { name: 'Mapa' }).click();
  const originSelect = page.getByRole('combobox').nth(1);
  const driverOption = originSelect.locator('option').filter({ hasText: 'Repartidor E2E 1' }).first();
  await originSelect.selectOption((await driverOption.getAttribute('value'))!);
  await expect(page.getByText('Datos del repartidor')).toBeVisible();
  await page.getByRole('button', { name: '+ Cargar stock' }).click();
  const transferProductRow = page.getByText('Bolsa E2E 5 kg', { exact: true }).locator('../..');
  await transferProductRow.locator('input[type=number]').fill('3');
  await page.getByRole('button', { name: 'Confirmar carga' }).click();
  await expect(page.getByText('TRANSFERENCIA DE STOCK')).toHaveCount(0);
  const plantAfterTransfer = (await apiGet(request, '/inventario', supervisorToken)).find((item: any) => item.productoId === seed.product.id);
  const vehicleStockAfter = await apiGet(request, `/vehiculos/${vehicleId}/stock`, supervisorToken);
  expect(plantAfterTransfer.stockActual).toBe(plantAfterEntry.stockActual - 3);
  expect(vehicleStockAfter.find((item: any) => item.productoId === seed.product.id).stockFisico)
    .toBe(vehicleStockBefore.find((item: any) => item.productoId === seed.product.id).stockFisico + 3);
  const transferKardex = await apiGet(request, `/inventario/kardex?productoId=${seed.product.id}`, supervisorToken);
  expect(transferKardex.filter((item: any) => item.transferenciaId && item.motivo === 'Carga de planta a veh\u00edculo')).toHaveLength(2);

  await page.getByRole('button', { name: 'Bandeja' }).click();
  await page.locator('#cliente-pedido-supervisor').selectOption({ label: 'Bodega E2E Uno' });
  await page.getByRole('button', { name: '+ Crear pedido' }).click();
  const orderProduct = page.locator('article').filter({ hasText: 'Bolsa E2E 5 kg' }).last();
  await expect(orderProduct).toBeVisible();
  await orderProduct.getByRole('button', { name: '+' }).click();
  await orderProduct.getByRole('button', { name: '+' }).click();
  await page.getByRole('button', { name: 'Confirmar pedido' }).click();
  await expect(page.getByText('Resumen del pedido')).toHaveCount(0);
  const orders = await apiGet(request, '/pedidos', supervisorToken);
  expect(orders).toHaveLength(1);
  const order = orders[0];
  expect(order.estadoAsignacion).toBeTruthy();
  expect(order.repartidorId || order.entregasParciales?.length).toBeTruthy();
  const drivers = await apiGet(request, '/repartidores', supervisorToken);
  expect(drivers.some((item: any) => item.ubicacionActual?.latitud != null)).toBeTruthy();

  await page.getByRole('button', { name: 'Mapa' }).click();
  await page.getByRole('combobox').first().selectOption({ label: 'Bodega E2E Uno' });
  await page.getByRole('button', { name: 'Comparar repartidores por tiempo' }).click();
  await expect(page.getByText('Menor tiempo estimado por carretera')).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: '+ Crear pedido' }).click();
  const mapOrderProduct = page.locator('article').filter({ hasText: 'Bolsa E2E 5 kg' }).last();
  await expect(mapOrderProduct).toBeVisible();
  await mapOrderProduct.getByRole('button', { name: '+' }).click();
  await page.getByRole('button', { name: 'Confirmar pedido' }).click();
  await expect(page.getByText('Resumen del pedido')).toHaveCount(0);
  const ordersAfterMap = await apiGet(request, '/pedidos', supervisorToken);
  expect(ordersAfterMap).toHaveLength(2);
  const mapCreatedOrder = ordersAfterMap.find((item: any) => item.id !== order.id);
  expect(mapCreatedOrder?.estadoAsignacion).toBeTruthy();
  expect(mapCreatedOrder?.repartidorId || mapCreatedOrder?.entregasParciales?.length).toBeTruthy();

  const description = 'Supervisor E2E incident report verification';
  const incidence = await request.post(`${apiOrigin}/incidencias`, {
    headers: { authorization: `Bearer ${supervisorToken}` },
    data: { pedidoId: order.id, tipo: 'OTRO', descripcion: description, idempotencyKey: `supervisor-inc-${Date.now()}` },
  });
  expect(incidence.status(), await incidence.text()).toBe(201);
  await page.getByRole('button', { name: 'Reportes' }).click();
  const row = page.locator('tr').filter({ hasText: description }).first();
  await expect(row).toBeVisible();
  await expect(row.getByRole('cell').nth(1)).toContainText('#PED-');
  await expect(row).toContainText('Repartidor E2E');
  await expect(row).toContainText('Moto E2E');

  for (const token of [clientToken, driverToken]) {
    const inventoryResponse = await request.get(`${apiOrigin}/inventario`, { headers: { authorization: `Bearer ${token}` } });
    const adminCatalogResponse = await request.get(`${apiOrigin}/productos/admin`, { headers: { authorization: `Bearer ${token}` } });
    expect(inventoryResponse.status()).toBe(403);
    expect(adminCatalogResponse.status()).toBe(403);
  }
});
