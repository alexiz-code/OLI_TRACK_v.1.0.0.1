import { execFileSync } from 'node:child_process';
import { readFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';

type Seed = {
  testPassword: string;
  users: {
    admin: { id: string; email: string };
    clients: { id: string; clienteId: string; email: string }[];
    drivers: { userId: string; repartidorId: string; vehiculoId: string; email: string }[];
  };
  product: { id: string; unitPrice: number; weightKg: number };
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
}

async function loadAdminOrder(request: APIRequestContext) {
  const adminToken = await signIn(request, seed.users.admin.email);
  let orders: any[] = [];
  for (let attempt = 0; attempt < 15; attempt += 1) {
    orders = await apiGet(request, '/pedidos', adminToken);
    if (orders.length === 1 && orders[0].entregasParciales?.length === 4) break;
    await new Promise(resolve => setTimeout(resolve, 1000));
  }
  expect(orders).toHaveLength(1);
  expect(orders[0].entregasParciales).toHaveLength(4);
  return { order: orders[0], adminToken };
}

test('pedido único de 50 bolsas, 4 entregas y reporte de S/ 500', async ({ page, browser, request }) => {
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const quantities = order.entregasParciales.map((delivery: any) => delivery.productos[0].cantidadAsignada).sort((a: number, b: number) => a - b);
  expect(quantities).toEqual([10, 10, 15, 15]);
  expect(order.total).toBe(500);
  expect(order.entregasParciales.reduce((sum: number, delivery: any) => sum + delivery.productos[0].cantidadAsignada, 0)).toBe(50);

  const ownerToken = await signIn(request, seed.users.clients[0].email);
  const ownerOrders = await apiGet(request, '/pedidos/mis-pedidos', ownerToken);
  expect(ownerOrders).toHaveLength(1);
  expect(ownerOrders[0].entregasParciales).toHaveLength(4);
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
    await login(driverPage, driver!.email);
    await expect(driverPage.getByText('Bolsa E2E 5 kg', { exact: true })).toBeVisible();
    await expect(driverPage.getByText(new RegExp(`${delivery.productos[0].cantidadAsignada} unidades`))).toBeVisible();
    await driverPage.getByRole('button', { name: 'Iniciar mi ruta' }).click();
    if (delivery === order.entregasParciales[0]) {
      await driverPage.getByRole('button', { name: 'Reportar incidencia' }).click();
      await driverPage.getByPlaceholder('Describe brevemente qué ocurrió').fill('Incidencia E2E de verificación de la dirección.');
      await driverPage.getByRole('button', { name: 'Enviar reporte' }).click();
    }
    await driverPage.getByRole('button', { name: 'Marcar llegada' }).click();
    await driverPage.getByRole('button', { name: 'Confirmar entrega' }).click();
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

  for (let index = 0; index < seed.users.drivers.length; index += 1) {
    const vehicle = seed.users.drivers[index].vehiculoId;
    const stocks = await apiGet(request, `/vehiculos/${vehicle}/stock`, adminToken);
    const productStock = stocks.find((stock: any) => stock.productoId === seed.product.id);
    expect(productStock.reservado).toBe(0);
    expect(productStock.entregado).toBe(seed.vehicleQuantities[index]);
  }

  const reservations = (await firestoreCollection(request, 'reservasStock'))
    .filter((document: any) => document.fields.pedidoId?.stringValue === order.id);
  expect(reservations).toHaveLength(4);
  expect(new Set(reservations.map((reservation: any) => reservation.name)).size).toBe(4);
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
  expect(deliveryMoves).toHaveLength(4);
  expect(deliveryMoves.reduce((sum: number, move: any) => sum + Number(move.fields.cantidad.integerValue), 0)).toBe(50);
  const plantStock = await apiGet(request, `/inventario/producto/${seed.product.id}`, adminToken);
  expect(plantStock.stockActual).toBe(50);
  const kardex = await apiGet(request, `/inventario/producto/${seed.product.id}/kardex`, adminToken);
  expect(kardex.filter((movement: any) => movement.tipoMovimiento === 'SALIDA'
      && movement.motivo?.startsWith('ENTREGA PARCIAL'))
    .reduce((sum: number, movement: any) => sum + movement.cantidad, 0)).toBe(50);

  const incidenceResponse = await request.get(`${apiOrigin}/incidencias`, { headers: { authorization: `Bearer ${adminToken}` } });
  expect(incidenceResponse.ok()).toBeTruthy();
  expect((await incidenceResponse.json()).some((incidence: any) => incidence.pedidoId === order.id)).toBeTruthy();

  const adminPage = await browser.newPage();
  await login(adminPage, seed.users.admin.email);
  await adminPage.getByRole('button', { name: 'Reportes' }).click();
  await expect(adminPage.getByText('Pedidos totales', { exact: true })).toBeVisible();
  await expect(adminPage.getByText('S/. 500.00', { exact: true }).first()).toBeVisible();
  await adminPage.close();

  const supervisorPage = await browser.newPage();
  await login(supervisorPage, seed.users.supervisor.email);
  await expect(supervisorPage.getByText('Bandeja de Despacho y Supervisión')).toBeVisible();
  await expect(supervisorPage.getByText(/Reparto compartido · 4 motos/)).toBeVisible();
  await supervisorPage.close();
});

test('entrega fallida e incidencia desde el repartidor; pérdida confirmada y autorización por rol', async ({ page, browser, request }) => {
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const failedDelivery = order.entregasParciales[0];
  const failedDriver = seed.users.drivers.find(driver => driver.repartidorId === failedDelivery.repartidorId)!;
  const otherDelivery = order.entregasParciales.find((delivery: any) => delivery.repartidorId !== failedDelivery.repartidorId)!;
  const otherDriver = seed.users.drivers.find(driver => driver.repartidorId === otherDelivery.repartidorId)!;

  const client2Token = await signIn(request, seed.users.clients[1].email);
  const privateOrder = await request.get(`${apiOrigin}/pedidos/${order.id}`, { headers: { authorization: `Bearer ${client2Token}` } });
  expect([403, 404]).toContain(privateOrder.status());
  const privateRoute = await request.get(`${apiOrigin}/rutas/entregas/${order.entregasParciales[0].id}`, {
    headers: { authorization: `Bearer ${client2Token}` },
  });
  expect(privateRoute.status()).toBe(403);
  const client2Orders = await apiGet(request, '/pedidos/mis-pedidos', client2Token);
  expect(client2Orders).toHaveLength(0);

  await login(page, failedDriver.email);
  await page.getByRole('button', { name: 'Iniciar mi ruta' }).click();

  const otherDriverToken = await signIn(request, otherDriver.email);
  const unauthorizedConfirm = await request.patch(
    `${apiOrigin}/pedidos/${order.id}/entregas/${failedDelivery.id}/confirmar`,
    { headers: { authorization: `Bearer ${otherDriverToken}` } },
  );
  expect(unauthorizedConfirm.status(), await unauthorizedConfirm.text()).toBe(403);

  await page.getByRole('button', { name: 'Reportar incidencia' }).click();
  await page.getByPlaceholder('Describe brevemente qué ocurrió').fill('Producto con daño visible durante la entrega de prueba.');
  await page.getByRole('button', { name: 'Enviar reporte' }).click();
  await page.getByRole('button', { name: 'No se pudo entregar' }).click();
  await page.getByPlaceholder('¿Qué ocurrió? (cliente ausente, dirección incorrecta, etc.)').fill('Producto dañado; queda en custodia hasta evaluación.');
  await page.getByRole('button', { name: 'Registrar', exact: true }).click();
  await expect(page.getByText('FALLIDA', { exact: true })).toBeVisible();

  const incidences = await apiGet(request, `/incidencias/pedido/${order.id}`, adminToken);
  const stockBeforeResolution = (await apiGet(request, `/vehiculos/${failedDelivery.vehiculoId}/stock`, adminToken))
    .find((stock: any) => stock.productoId === seed.product.id);
  const failedQuantity = failedDelivery.productos.reduce((sum: number, line: any) =>
    sum + line.cantidadAsignada - line.cantidadEntregada, 0);
  expect(incidences.some((incidence: any) => incidence.descripcion.includes('daño visible'))).toBeTruthy();

  const adminPage = await browser.newPage();
  await login(adminPage, seed.users.admin.email);
  await adminPage.getByRole('button', { name: 'Pedidos' }).click();
  await adminPage.getByRole('button', { name: 'Resolver entrega fallida' }).click();
  const dialog = adminPage.getByRole('dialog');
  await dialog.locator('select').selectOption('REGISTRAR_PERDIDA_O_DANO');
  await dialog.getByPlaceholder('Describe qué ocurrió y quién verificó el producto').fill('Pérdida/daño confirmada físicamente para la prueba local.');
  await dialog.getByRole('checkbox').check();
  await dialog.getByRole('button', { name: 'Confirmar resolución' }).click();

  await expect(dialog).toBeHidden({ timeout: 15_000 });
  const after = await apiGet(request, `/pedidos/${order.id}`, adminToken);
  const resolved = after.entregasParciales.find((delivery: any) => delivery.id === failedDelivery.id);
  expect(resolved.estado).toBe('RESUELTA');
  expect(resolved.resoluciones.at(-1)).toMatchObject({ accion: 'REGISTRAR_PERDIDA_O_DANO', confirmacionFisica: true });
  const stockAfterResolution = (await apiGet(request, `/vehiculos/${failedDelivery.vehiculoId}/stock`, adminToken))
    .find((stock: any) => stock.productoId === seed.product.id);
  expect(stockAfterResolution.reservado).toBe(0);
  expect(stockAfterResolution.cargado).toBe(stockBeforeResolution.cargado - failedQuantity);
  const lossKardex = (await apiGet(request, `/inventario/producto/${seed.product.id}/kardex`, adminToken))
    .find((movement: any) => movement.tipoMovimiento === 'SALIDA' && movement.cantidad === failedQuantity
      && movement.motivo.includes('prueba local.'));
  expect(lossKardex).toBeTruthy();
  const reserve = await request.get(`http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/reservasStock/${failedDelivery.reservaId}`,
    { headers: { authorization: 'Bearer owner' } });
  expect(reserve.ok()).toBeTruthy();
  expect((await reserve.json()).fields.estado.stringValue).toBe('PERDIDA');
  await adminPage.close();
});
