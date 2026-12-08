import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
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
  // SSR inputs exist before Angular attaches the reactive form.
  await page.locator('app-login:not([ngh])').waitFor();
  await page.locator('#email').fill(email);
  await page.locator('#password').fill(seed.testPassword);
  await page.locator('form button[type=submit]').click();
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

async function firestoreWrite(request: APIRequestContext, collection: string, id: string, fields: Record<string, unknown>) {
  const response = await request.patch(
    `http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/${collection}/${encodeURIComponent(id)}`,
    { headers: { authorization: 'Bearer owner' }, data: { fields } },
  );
  if (!response.ok()) throw new Error(`Firestore write ${collection}/${id}: ${response.status()} ${await response.text()}`);
  return response.json();
}

function closureTurnId(fecha: string, repartidorId: string, vehiculoId: string): string {
  const bytes = createHash('md5').update(`${fecha}|${repartidorId}|${vehiculoId}`, 'utf8').digest();
  bytes[6] = (bytes[6] & 0x0f) | 0x30;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = bytes.toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

async function createFiftyBagOrder(page: Page, requestedQuantity = 50) {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/login');
  // SSR inputs exist before Angular attaches the reactive form.
  await page.locator('app-login:not([ngh])').waitFor();
  await page.locator('#email').fill(seed.users.clients[0].email);
  await page.locator('#password').fill(seed.testPassword);
  await page.locator('form button[type=submit]').click();
  await expect(page.getByText('Cliente registrado')).toBeVisible();

  const productCard = page.locator('article').filter({ hasText: 'Bolsa E2E 5 kg' }).first();
  await expect(productCard.getByText('Disponible', { exact: true })).toBeVisible();
  await expect(productCard.getByRole('spinbutton', { name: 'Cantidad solicitada' })).toHaveCount(0);
  await productCard.getByRole('button', { name: 'Agregar al carrito' }).click();
  for (let i = 1; i < requestedQuantity; i++) await page.locator('aside').getByRole('button', { name: 'Aumentar cantidad de Bolsa E2E 5 kg' }).click();
  await expect(page.locator('aside').getByText(String(requestedQuantity), { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Completar pedido' }).click();
  await page.getByRole('button', { name: 'EFECTIVO', exact: true }).click();
  await page.getByLabel('Dirección de entrega').fill('Av. Mariscal Cáceres');
  await page.getByLabel('Distrito de entrega').selectOption({ label: 'San Juan Bautista' });
  const guardado = page.waitForResponse(r => r.url().endsWith('/api/pedidos') && r.request().method() === 'POST');
  await page.getByRole('button', { name: 'Confirmar pedido', exact: true }).click();
  const pedidoResponse = await guardado;
  expect(pedidoResponse.ok(), await pedidoResponse.text()).toBeTruthy();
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

test('assignment notification reaches only its driver and does not repeat on reload', async ({ page, browser, request }) => {
  test.setTimeout(120_000);
  const driverPages = await Promise.all(seed.users.drivers.slice(0, 2).map(async driver => {
    const driverPage = await browser.newPage({ permissions: ['geolocation'], geolocation: { latitude: -13.1588, longitude: -74.2239 } });
    await driverPage.addInitScript(() => {
      const audio = window.AudioContext;
      if (!audio) return;
      const original = audio.prototype.createOscillator;
      audio.prototype.createOscillator = function (this: AudioContext) {
        const oscillator = original.call(this);
        const start = oscillator.start.bind(oscillator);
        oscillator.start = (when?: number) => {
          const count = Number(sessionStorage.getItem('assignmentToneCount') ?? '0') + 1;
          sessionStorage.setItem('assignmentToneCount', String(count));
          start(when);
        };
        return oscillator;
      };
    });
    await login(driverPage, driver.email);
    await expect(driverPage.getByRole('heading', { name: 'Notificaciones' })).toHaveCount(0);
    await driverPage.getByRole('button', { name: 'Activar sonido' }).click();
    await expect(driverPage.getByText('Sonido activado')).toBeVisible();
    return driverPage;
  }));

  const clientPage = await browser.newPage();
  await createFiftyBagOrder(clientPage, 5);
  const adminToken = await signIn(request, seed.users.admin.email);
  let order: any;
  await expect.poll(async () => {
    const orders = await apiGet(request, '/pedidos', adminToken);
    order = orders[0];
    return order?.repartidorId ?? order?.entregasParciales?.[0]?.repartidorId ?? '';
  }, { timeout: 45_000 }).not.toBe('');
  const assignedIds = new Set<string>(order.entregasParciales?.length
    ? order.entregasParciales.map((delivery: any) => delivery.repartidorId)
    : [order.repartidorId].filter(Boolean));
  expect(assignedIds.size).toBe(1);
  const selectedDriver = seed.users.drivers.find(driver => assignedIds.has(driver.repartidorId));
  expect(selectedDriver).toBeTruthy();
  const selectedPage = driverPages[seed.users.drivers.indexOf(selectedDriver!)];
  const otherDriver = seed.users.drivers.find(driver => driver.repartidorId !== selectedDriver!.repartidorId)!;
  const otherPage = driverPages[seed.users.drivers.indexOf(otherDriver)];
  const visibleNumber = order.numeroComercial ?? order.id;
  await expect(selectedPage.getByRole('heading', { name: 'Notificaciones' })).toHaveCount(0);
  await expect(otherPage.getByRole('heading', { name: 'Notificaciones' })).toHaveCount(0);
  const selectedToken = await signIn(request, selectedDriver!.email);
  const otherToken = await signIn(request, otherDriver.email);
  await expect.poll(async () => (await apiGet(request, '/notificaciones/mias', selectedToken)).some((item: any) => item.pedidoId === order.id), { timeout: 20_000 }).toBeTruthy();
  expect((await apiGet(request, '/notificaciones/mias', otherToken)).some((item: any) => item.pedidoId === order.id)).toBeFalsy();
  {
    await expect.poll(() => selectedPage.evaluate(() => Number(sessionStorage.getItem('assignmentToneCount') ?? '0')), { timeout: 15_000 }).toBe(1);
    const beforeReload = await selectedPage.evaluate(() => Number(sessionStorage.getItem('assignmentToneCount') ?? '0'));
    await selectedPage.reload();
    await expect(selectedPage.getByRole('heading', { name: 'Notificaciones' })).toHaveCount(0);
    await expect(selectedPage.getByRole('button', { name: 'Activar sonido' })).toBeVisible();
    expect(await selectedPage.evaluate(() => Number(sessionStorage.getItem('assignmentToneCount') ?? '0'))).toBe(beforeReload);
  }
  await Promise.all([...driverPages, clientPage].map(p => p.close()));
});

test('admin and supervisor open Yape and Plin order receipts through the protected download action', async ({ page, browser, request }) => {
  test.setTimeout(120_000);
  await createFiftyBagOrder(page);
  const { order } = await loadAdminOrder(request);
  const fieldsByMethod = {
    YAPE: { stringValue: 'YAPE' },
    PLIN: { stringValue: 'PLIN' },
  };
  const receiptUrl = `/api/pedidos/${order.id}/evidencia/archivo`;
  for (const method of ['YAPE', 'PLIN'] as const) {
    const updateMask = new URLSearchParams();
    for (const field of ['metodoPago', 'evidenciaUrl', 'evidenciaStoragePath', 'evidenciaContentType']) {
      updateMask.append('updateMask.fieldPaths', field);
    }
    const update = await request.patch(
      `http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/pedidos/${order.id}?${updateMask}`,
      { headers: { authorization: 'Bearer owner' }, data: { fields: {
        metodoPago: fieldsByMethod[method], evidenciaUrl: { stringValue: receiptUrl },
        evidenciaStoragePath: { stringValue: `evidencias/${order.id}/${method.toLowerCase()}.png` },
        evidenciaContentType: { stringValue: 'image/png' },
      } } },
    );
    expect(update.ok(), await update.text()).toBeTruthy();

    const managerPages = await Promise.all([
      (async () => { const p = await browser.newPage(); await login(p, seed.users.admin.email); await p.getByRole('button', { name: 'Pedidos' }).click(); return p; })(),
      (async () => { const p = await browser.newPage(); await login(p, seed.users.supervisor.email); await p.getByRole('button', { name: 'Bandeja' }).click(); return p; })(),
    ]);
    const imageBody = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/bWQAAAAASUVORK5CYII=', 'base64');
    for (const managerPage of managerPages) {
      await managerPage.route(`**${receiptUrl}`, route => route.fulfill({ status: 200, contentType: 'image/png', body: imageBody }));
      await expect(managerPage.getByText(method, { exact: true }).first()).toBeVisible();
      await managerPage.getByRole('button', { name: 'Ver comprobante' }).click();
      await expect(managerPage.getByRole('dialog', { name: 'Comprobante de pago' })).toBeVisible();
      await expect(managerPage.getByRole('img', { name: 'Comprobante de pago' })).toBeVisible();
      await managerPage.getByRole('button', { name: 'Regresar' }).click();
    }
    await Promise.all(managerPages.map(managerPage => managerPage.close()));
  }
});

test('pedido único de 50 bolsas en 20/30, reparto automático y reporte de S/ 500', async ({ page, browser, request }) => {
  test.setTimeout(180_000);
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  expect(order.direccionEntrega).toBe('Av. Mariscal Cáceres');
  expect(order.distritoEntrega).toBe('San Juan Bautista');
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
  expect(finalOrder.distritoEntrega).toBe('San Juan Bautista');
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
  expect(revenuesByDriver.reduce((sum: number, row: any) => sum + row.cobrosEfectivo, 0)).toBe(2);
  expect(revenuesByDriver.reduce((sum: number, row: any) => sum + row.ingresosEfectivo, 0)).toBe(500);
  expect(revenuesByDriver.reduce((sum: number, row: any) => sum + row.ingresosYape + row.ingresosPlin, 0)).toBe(0);

  // Both partial-delivery rows display the generated order's creation clock,
  // while retaining their own ETA and measured assignment-to-confirmation time.
  const limaDate = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(new Date());
  const createdAtUpdate = await request.patch(
    `http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/pedidos/${order.id}?updateMask.fieldPaths=creadoEn`,
    { headers: { authorization: 'Bearer owner' }, data: { fields: { creadoEn: { timestampValue: `${limaDate}T20:34:18-05:00` } } } },
  );
  expect(createdAtUpdate.ok(), await createdAtUpdate.text()).toBeTruthy();
  const quality = await apiGet(request, `/operaciones/calidad-eta?desde=${limaDate}&hasta=${limaDate}`, adminToken);
  const orderRows = quality.filter((row: any) => row.zona === 'Zona San Juan Bautista E2E' && row.horaPedido === '20:34:18');
  expect(orderRows).toHaveLength(2);
  expect(orderRows.every((row: any) => row.entregas === 1 && row.estimado > 0 && row.real >= 0)).toBeTruthy();
  const removeDistrict = await request.patch(
    `http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/pedidos/${order.id}?updateMask.fieldPaths=distritoEntrega`,
    { headers: { authorization: 'Bearer owner' }, data: { fields: {} } },
  );
  expect(removeDistrict.ok(), await removeDistrict.text()).toBeTruthy();
  const legacyQuality = await apiGet(request, `/operaciones/calidad-eta?desde=${limaDate}&hasta=${limaDate}`, adminToken);
  expect(legacyQuality.filter((row: any) => row.zona === 'Zona no identificada' && row.horaPedido === '20:34:18')).toHaveLength(2);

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
  await expect(supervisorPage.getByRole('heading', { name: /Bandeja de Despacho y Supervisión/ })).toBeVisible();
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

test('catálogo cliente no expone cantidades y reservaciones futuras quedan fuera de despacho con permisos por rol', async ({ page, browser, request }) => {
  const client = seed.users.clients[0];
  const clientToken = await signIn(request, client.email);
  const catalog = await apiGet(request, '/productos', clientToken);
  expect(catalog.length).toBeGreaterThan(0);
  expect(catalog[0].stockDisponible).toBeUndefined();
  expect(typeof catalog[0].disponible).toBe('boolean');
  const productDetail = await apiGet(request, `/productos/${seed.product.id}`, clientToken);
  expect(productDetail.stockDisponible).toBeUndefined();
  const adminTokenForStock = await signIn(request, seed.users.admin.email);
  const authorizedCatalog = await apiGet(request, '/productos/admin', adminTokenForStock);
  expect(typeof authorizedCatalog.find((item: any) => item.id === seed.product.id).stockDisponible).toBe('number');

  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(new Date());
  const tomorrow = new Date(`${today}T12:00:00-05:00`); tomorrow.setDate(tomorrow.getDate() + 1);
  const futureDate = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(tomorrow);
  const data = (idempotencyKey: string, quantity = 1, date = futureDate) => ({
    idempotencyKey, fechaEntrega: date, horaEntrega: '12:30', distritoEntrega: 'San Juan Bautista', productos: [{ productoId: seed.product.id, cantidad: quantity }],
  });
  const ownCreate = await request.post(`${apiOrigin}/reservaciones-pedido`, {
    headers: { authorization: `Bearer ${clientToken}` }, data: data('e2e-reserva-client-1'),
  });
  expect(ownCreate.status(), await ownCreate.text()).toBe(201);
  const own = await ownCreate.json();
  expect(own.estado).toBe('PROGRAMADA'); expect(own.fechaEntrega).toBe(futureDate); expect(own.horaEntrega).toBe('12:30');
  expect(own.productos[0].cantidad).toBe(1);
  const retried = await request.post(`${apiOrigin}/reservaciones-pedido`, { headers: { authorization: `Bearer ${clientToken}` }, data: data('e2e-reserva-client-1', 7) });
  expect(retried.status()).toBe(201); expect((await retried.json()).id).toBe(own.id);
  expect((await apiGet(request, '/reservaciones-pedido/mias', clientToken)).some((item: any) => item.id === own.id)).toBeTruthy();
  const forbidden = await request.get(`${apiOrigin}/reservaciones-pedido`, { headers: { authorization: `Bearer ${clientToken}` } });
  expect(forbidden.status()).toBe(403);
  const forbiddenCreate = await request.post(`${apiOrigin}/reservaciones-pedido/cliente/${seed.users.clients[1].clienteId}`, {
    headers: { authorization: `Bearer ${clientToken}` }, data: data('e2e-reserva-forbidden', 1),
  });
  expect(forbiddenCreate.status()).toBe(403);

  const invalid = await request.post(`${apiOrigin}/reservaciones-pedido`, { headers: { authorization: `Bearer ${clientToken}` }, data: data('e2e-reserva-invalid', 0) });
  expect(invalid.status()).toBe(400);
  const excessive = await request.post(`${apiOrigin}/reservaciones-pedido`, { headers: { authorization: `Bearer ${clientToken}` }, data: data('e2e-reserva-excessive', 999999) });
  expect(excessive.status(), await excessive.text()).toBe(201);
  expect((await excessive.json()).estado).toBe('PROGRAMADA'); // No stock is reserved until its preparation window.
  const past = await request.post(`${apiOrigin}/reservaciones-pedido`, { headers: { authorization: `Bearer ${clientToken}` }, data: data('e2e-reserva-past', 1, '2020-01-01') });
  expect(past.status()).toBe(400);
  const invalidOrderQuantity = await request.post(`${apiOrigin}/pedidos`, { headers: { authorization: `Bearer ${clientToken}` }, data: { direccionEntrega: 'Prueba', metodoPago: 'EFECTIVO', productos: [{ productoId: seed.product.id, cantidad: 0 }] } });
  expect(invalidOrderQuantity.status()).toBe(400);
  const overstockOrder = await request.post(`${apiOrigin}/pedidos`, { headers: { authorization: `Bearer ${clientToken}` }, data: { direccionEntrega: 'Prueba', metodoPago: 'EFECTIVO', productos: [{ productoId: seed.product.id, cantidad: 999999 }] } });
  expect(overstockOrder.status()).toBe(400);
  expect((await overstockOrder.text()).toLowerCase()).toContain('no hay disponibilidad para la cantidad solicitada');

  for (const user of [seed.users.admin, seed.users.supervisor]) {
    const token = await signIn(request, user.email);
    const created = await request.post(`${apiOrigin}/reservaciones-pedido/cliente/${client.clienteId}`, {
      headers: { authorization: `Bearer ${token}` }, data: data(`e2e-reserva-${user.email}`, 2),
    });
    expect(created.status(), await created.text()).toBe(201);
    const saved = await created.json();
    expect(saved.clienteId).toBe(client.clienteId); expect(saved.fechaEntrega).toBe(futureDate); expect(saved.horaEntrega).toBe('12:30');
    expect(saved.productos[0].cantidad).toBe(2); expect(saved.estado).toBe('PROGRAMADA');
    expect((await apiGet(request, '/reservaciones-pedido', token)).some((item: any) => item.id === saved.id)).toBeTruthy();
  }
  const foreignReservation = await request.post(`${apiOrigin}/reservaciones-pedido/cliente/${seed.users.clients[1].clienteId}`, {
    headers: { authorization: `Bearer ${adminTokenForStock}` }, data: data('e2e-reserva-foreign', 1),
  });
  expect(foreignReservation.status()).toBe(201);
  expect((await apiGet(request, '/reservaciones-pedido/mias', clientToken)).some((item: any) => item.clienteId === seed.users.clients[1].clienteId)).toBeFalsy();
  expect(await firestoreCollection(request, 'pedidos')).toHaveLength(0);

  await page.setViewportSize({ width: 390, height: 844 });
  await login(page, client.email);
  const card = page.locator('article').filter({ hasText: 'Bolsa E2E 5 kg' }).first();
  await expect(card.getByText('Disponible', { exact: true })).toBeVisible();
  await expect(card).not.toContainText(/Disponible:\s*\d/);
  await expect(card.getByRole('spinbutton', { name: 'Cantidad solicitada' })).toHaveCount(0);
  await card.getByRole('button', { name: 'Agregar al carrito' }).click();
  await page.locator('aside').getByRole('button', { name: 'Aumentar cantidad de Bolsa E2E 5 kg' }).click();
  await page.locator('aside').getByRole('button', { name: 'Aumentar cantidad de Bolsa E2E 5 kg' }).click();
  const reservation = page.locator('app-reservacion-pedido');
  const postCountBeforeOpen = await firestoreCollection(request, 'reservacionesPedido');
  await reservation.getByRole('button', { name: /Pedir por reserv/ }).click();
  await expect(page.getByRole('heading', { name: 'Reservaciones registradas' })).toBeVisible();
  expect(await firestoreCollection(request, 'reservacionesPedido')).toHaveLength(postCountBeforeOpen.length);
  const dateInput = page.locator('input[name="fechaReservacion"]');
  const timeInput = page.locator('input[name="horaReservacion"]');
  await expect(dateInput).toHaveAttribute('min', today);
  await dateInput.fill(today);
  await expect(timeInput).toHaveAttribute('min', /^\d{2}:\d{2}$/);
  await dateInput.fill(futureDate);
  await timeInput.fill('12:30');
  await page.locator('select[name="distritoReservacion"]').selectOption({ label: 'San Juan Bautista' });
  await reservation.getByRole('spinbutton', { name: 'Cantidad para reservar de Bolsa E2E 5 kg' }).fill('0');
  await reservation.getByRole('button', { name: 'Cerrar reservaciones' }).click();
  await expect(page.locator('aside').getByText('3', { exact: true })).toBeVisible();
  expect((await firestoreCollection(request, 'reservacionesPedido')).length).toBe(postCountBeforeOpen.length);
  await reservation.getByRole('button', { name: /Pedir por reserv/ }).click();
  await dateInput.fill(futureDate);
  await timeInput.fill('12:30');
  await page.locator('select[name="distritoReservacion"]').selectOption({ label: 'San Juan Bautista' });
  const bolsaPrincipal = reservation.getByRole('spinbutton', { name: 'Cantidad para reservar de Bolsa E2E 5 kg' });
  const segundaBolsa = reservation.getByRole('spinbutton', { name: 'Cantidad para reservar de ' + seed.cashSplitProduct.name });
  await expect(bolsaPrincipal).toHaveValue('3');
  await reservation.getByRole('button', { name: 'Añadir una unidad de Bolsa E2E 5 kg' }).click();
  await segundaBolsa.fill('3');
  await reservation.getByRole('button', { name: 'Quitar una unidad de ' + seed.cashSplitProduct.name }).click();
  await expect(segundaBolsa).toHaveValue('2');
  await expect(page.locator('aside').getByText('3', { exact: true })).toBeVisible();
  const scheduled = page.waitForResponse(r => r.url().includes('/api/reservaciones-pedido') && r.request().method() === 'POST');
  await reservation.getByRole('button', { name: /Guardar reserv/ }).click();
  const scheduledResponse = await scheduled;
  expect(scheduledResponse.ok(), await scheduledResponse.text()).toBeTruthy();
  expect((await scheduledResponse.json()).productos).toEqual(expect.arrayContaining([
    expect.objectContaining({ productoId: seed.product.id, cantidad: 4 }),
    expect.objectContaining({ productoId: seed.cashSplitProduct.id, cantidad: 2 }),
  ]));
  await expect(page.getByText('PROGRAMADA').first()).toBeVisible();

  for (const user of [seed.users.admin, seed.users.supervisor]) {
    const rolePage = await browser.newPage();
    await rolePage.setViewportSize({ width: user.email === seed.users.admin.email ? 390 : 320, height: 800 });
    await login(rolePage, user.email);
    let managedReservation;
    if (user.email === seed.users.admin.email) {
      const customerSearch = rolePage.getByRole('searchbox', { name: 'Buscar cliente o negocio' });
      await customerSearch.fill('Bodega E2E Uno');
      await rolePage.getByRole('button').filter({ hasText: 'Bodega E2E Uno' }).first().click();
      managedReservation = rolePage.locator('app-reservacion-pedido').last();
      await managedReservation.getByRole('button', { name: /Pedir por reserv/ }).click();
    } else {
      managedReservation = rolePage.locator('app-reservacion-pedido').last();
      await managedReservation.getByRole('button', { name: /Pedir por reserv/ }).click();
      await managedReservation.locator('select[name="clienteReservacion"]').selectOption(client.clienteId);
    }
    await rolePage.locator('input[name="fechaReservacion"]').fill(futureDate);
    await rolePage.locator('input[name="horaReservacion"]').fill('12:30');
    await managedReservation.locator('select[name="distritoReservacion"]').selectOption({ label: 'San Juan Bautista' });
    const principal = managedReservation.getByRole('spinbutton', { name: 'Cantidad para reservar de Bolsa E2E 5 kg' });
    const secundaria = managedReservation.getByRole('spinbutton', { name: 'Cantidad para reservar de ' + seed.cashSplitProduct.name });
    await principal.fill('1');
    await secundaria.fill('3');
    await managedReservation.getByRole('button', { name: 'Quitar una unidad de Bolsa E2E 5 kg' }).click();
    await expect(principal).toHaveValue('0');
    await principal.fill('2');
    const managedCreate = rolePage.waitForResponse(r => r.url().includes(`/api/reservaciones-pedido/cliente/${client.clienteId}`) && r.request().method() === 'POST');
    await managedReservation.getByRole('button', { name: /Guardar reserv/ }).click();
    const managedResponse = await managedCreate;
    expect(managedResponse.status(), await managedResponse.text()).toBe(201);
    expect((await managedResponse.json()).productos).toEqual(expect.arrayContaining([
      expect.objectContaining({ productoId: seed.product.id, cantidad: 2 }),
      expect.objectContaining({ productoId: seed.cashSplitProduct.id, cantidad: 3 }),
    ]));
    await expect(rolePage.getByText('PROGRAMADA').first()).toBeVisible();
    await rolePage.close();
  }
  expect(await firestoreCollection(request, 'pedidos')).toHaveLength(0);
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
  test.skip(process.env.OLITRACK_VALHALLA_E2E !== '1', 'Requiere backend VALHALLA y motor local real o simulado.');
  test.setTimeout(90_000);
  const adminToken = await signIn(request, seed.users.admin.email);
  const clientToken = await signIn(request, seed.users.clients[0].email);
  const createOrder = (latitud: number, longitud: number) => request.post(`${apiOrigin}/pedidos`, {
    headers: { authorization: `Bearer ${clientToken}` },
    data: {
      direccionEntrega: 'Bodega con cola Valhalla, Ayacucho',
      ubicacionEntrega: { latitud, longitud },
      metodoPago: 'EFECTIVO',
      productos: [{ productoId: seed.product.id, cantidad: 2 }],
    },
  });

  const firstResponse = await createOrder(-13.1588, -74.2239);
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
  const vehiculo = await apiGet(request, `/vehiculos/${alternate.vehiculoId}`, adminToken);
  const convertido = await request.put(`${apiOrigin}/vehiculos/${alternate.vehiculoId}`, {
    headers: { authorization: `Bearer ${adminToken}` },
    data: { placa: vehiculo.placa, nombre: vehiculo.nombre, tipo: 'HATCHBACK', capacidadMaximaKg: vehiculo.capacidadMaximaKg },
  });
  expect(convertido.ok(), await convertido.text()).toBeTruthy();
  expect((await convertido.json()).tipo).toBe('HATCHBACK');
  const supervisor = await signIn(request, seed.users.supervisor.email);
  const comparacion = await request.post(`${apiOrigin}/rutas/comparar-repartidores`, {
    headers: { authorization: `Bearer ${supervisor}` },
    data: { latitudDestino: -13.1648, longitudDestino: -74.2185 },
  });
  expect(comparacion.ok(), await comparacion.text()).toBeTruthy();
  expect((await comparacion.json()).repartidores).toEqual(expect.arrayContaining(
    [driver, alternate].map(r => expect.objectContaining({ repartidorId: r.repartidorId, estado: 'OK', tipoEstimacion: 'ESTIMACION_BASE' }))));
  const desdeMapa = await apiGet(request, '/rutas/calcular?latitudOrigen=-13.158&longitudOrigen=-74.223'
    + '&latitudDestino=-13.1648&longitudDestino=-74.2185&repartidorId=' + alternate.repartidorId, adminToken);
  expect(desdeMapa.tipoEstimacion).toBe('ESTIMACION_BASE');
  expect(desdeMapa.geometria.length).toBeGreaterThanOrEqual(2);
  expect(desdeMapa.duracionMinutos).toBeGreaterThan(0);
  const disableAlternate = await request.patch(`${apiOrigin}/vehiculos/${alternate.vehiculoId}/estado`, {
    headers: { authorization: `Bearer ${adminToken}` },
    data: { estadoOperativo: 'MANTENIMIENTO', motivo: 'Aislar regresión de cola Valhalla' },
  });
  expect(disableAlternate.ok(), await disableAlternate.text()).toBeTruthy();

  const secondResponse = await createOrder(-13.1648, -74.2185);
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
  const cola = await apiGet(request, '/operaciones/cola', adminToken);
  expect(cola.colas.find((item: any) => item.repartidorId === driver.repartidorId).paradas)
    .toMatchObject([{ pedidoId: first.id, activa: true }, { pedidoId: second.id, activa: false, orden: 1 }]);
  if (process.env.OLITRACK_VALHALLA_SIMULADO === '1') {
    const log = await request.get('http://127.0.0.1:8002/__pruebas');
    expect(log.ok()).toBeTruthy();
    const consultas = await log.json();
    expect(consultas).toContainEqual(expect.objectContaining({
      costing: 'motorcycle',
      locations: [expect.anything(), expect.objectContaining({lat: -13.1588, lon: -74.2239}),
        expect.objectContaining({lat: -13.1648, lon: -74.2185})],
    }));
    expect(consultas).toContainEqual(expect.objectContaining({
      costing: 'auto',
      locations: [expect.objectContaining({ lat: -13.158, lon: -74.223 }),
        expect.objectContaining({ lat: -13.1648, lon: -74.2185 })],
    }));
  }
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

test('incidencia mecánica cierra el intento, reasigna el saldo y tolera envíos duplicados', async ({ page, browser, request }) => {
  test.setTimeout(90_000);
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

  const report = incidences.find((incidence: any) => incidence.descripcion.includes('daño visible'));
  expect(report.entregaParcialId).toBe(failedDelivery.id);
  const ownerDriver = await signIn(request, failedDriver.email);
  const unrelatedDriver = seed.users.drivers.find(item => item.repartidorId !== failedDelivery.repartidorId)!;
  const unrelatedDriverToken = await signIn(request, unrelatedDriver.email);
  expect((await request.get(`${apiOrigin}/incidencias/${report.id}`, {
    headers: { authorization: `Bearer ${ownerDriver}` },
  })).status()).toBe(200);
  expect((await request.get(`${apiOrigin}/incidencias/${report.id}`, {
    headers: { authorization: `Bearer ${unrelatedDriverToken}` },
  })).status()).toBe(403);
  const clientCannotReadCase = await request.get(`${apiOrigin}/incidencias/${report.id}`, {
    headers: { authorization: `Bearer ${client2Token}` },
  });
  expect(clientCannotReadCase.status()).toBe(403);
  const supervisorToken = await signIn(request, seed.users.supervisor.email);
  const driverCannotManageCase = await request.get(`${apiOrigin}/incidencias/${report.id}/acciones`, {
    headers: { authorization: `Bearer ${ownerDriver}` },
  });
  expect(driverCannotManageCase.status()).toBe(403);

  const supervisorPage = await browser.newPage();
  await login(supervisorPage, seed.users.supervisor.email);
  await supervisorPage.getByRole('button', { name: 'Seguimiento', exact: true }).click();
  const bandeja = supervisorPage.getByRole('heading', { name: 'Bandeja de incidencias' }).locator('../..');
  await expect(bandeja.getByText(/1 abiertas · 0 en revisión · 0 cerradas/)).toBeVisible();
  const caseRow = bandeja.getByRole('row').filter({ hasText: failedDelivery.id });
  await expect(caseRow).toBeVisible();
  await expect(caseRow).toContainText('Pasar a revisión');
  await caseRow.getByRole('button', { name: 'Ver caso' }).click();
  const caseDialog = supervisorPage.getByRole('dialog', { name: 'Caso de incidencia' });
  await expect(caseDialog.getByText('Producto con daño visible durante la entrega de prueba.', { exact: true })).toBeVisible();
  await expect(caseDialog.locator('p').filter({ hasText: 'Entrega asociada:' })).toContainText('RESUELTA');
  await expect(caseDialog.getByText('Cerrar caso')).toBeVisible();
  await expect(caseDialog.getByText('Primero registra la revisión del caso.')).toBeVisible();
  await caseDialog.getByRole('button', { name: 'Elegir acción' }).click();
  await caseDialog.getByPlaceholder('Describe por qué se cambia el estado').fill('Supervisor revisó la evidencia y la reasignación quedó asentada.');
  await caseDialog.getByRole('button', { name: 'Confirmar cambio' }).click();
  await expect(caseDialog.locator('p').filter({ hasText: 'Estado:' })).toContainText('EN_REVISION');
  await expect(caseDialog.getByText(/El pedido asociado sigue|La entrega asociada sigue/)).toHaveCount(0);
  await expect(caseDialog.getByRole('button', { name: 'Elegir acción' })).toHaveCount(1);
  await caseDialog.getByRole('button', { name: 'Elegir acción' }).click();
  await caseDialog.getByPlaceholder('Describe por qué se cambia el estado').fill('Caso resuelto: la entrega original se cerró y su saldo se reasignó.');
  await caseDialog.getByRole('button', { name: 'Confirmar cambio' }).click();
  await expect(caseDialog.locator('p').filter({ hasText: 'Estado:' })).toContainText('CERRADA');

  const closedCase = await apiGet(request, `/incidencias/${report.id}`, adminToken);
  expect(closedCase.historialCambios.map((item: any) => item.estado)).toEqual(['ABIERTA', 'EN_REVISION', 'CERRADA']);
  expect(closedCase.historialCambios.at(-1).motivo).toContain('Caso resuelto');
  const staleTransition = await request.patch(`${apiOrigin}/incidencias/${report.id}/estado`, {
    headers: { authorization: `Bearer ${supervisorToken}` },
    data: { estadoActual: 'ABIERTA', estado: 'EN_REVISION', motivo: 'Intento con estado anterior', operacionId: `stale-case-${Date.now()}` },
  });
  expect(staleTransition.status()).toBe(409);
  const closeHistoryLength = closedCase.historialCambios.length;
  const repeatedClose = await request.patch(`${apiOrigin}/incidencias/${report.id}/estado`, {
    headers: { authorization: `Bearer ${supervisorToken}` },
    data: { estadoActual: 'EN_REVISION', estado: 'CERRADA', motivo: closedCase.historialCambios.at(-1).motivo,
      operacionId: closedCase.historialCambios.at(-1).operacionId },
  });
  expect(repeatedClose.ok(), await repeatedClose.text()).toBeTruthy();
  expect((await repeatedClose.json()).historialCambios).toHaveLength(closeHistoryLength);
  await caseDialog.getByRole('button', { name: 'Cerrar', exact: true }).click();
  await expect(caseRow).toHaveCount(0);
  await supervisorPage.reload();
  await supervisorPage.getByRole('button', { name: 'Seguimiento', exact: true }).click();
  await expect(bandeja.getByText(/0 abiertas · 0 en revisión · 1 cerradas/)).toBeVisible();
  await bandeja.getByLabel('Estado', { exact: true }).selectOption('CERRADA');
  await expect(bandeja.getByRole('row').filter({ hasText: 'Falla mecánica' })).toContainText('CERRADA');
  await supervisorPage.close();
});

for (const [tipoCancelacion, motivoCancelacion] of [
  ['Dirección incorrecta', 'La dirección indicada no existe.'],
  ['Cliente ausente', 'El cliente no se encuentra en el domicilio.'],
]) test(`incidencia por ${tipoCancelacion} después de llegada conserva solo el ingreso entregado`, async ({ page, browser, request }) => {
  test.setTimeout(90_000);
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

  const token = await signIn(request, segundoRepartidor.email);
  const intentoObsoleto = await request.patch(`${apiOrigin}/pedidos/${order.id}/estado`, {
    headers: { authorization: `Bearer ${token}` },
    data: { estado: 'CANCELADO', comentario: 'Esta parte ya cerró', entregaEsperadaId: entregada.id },
  });
  expect(intentoObsoleto.status()).toBe(409);

  const otherContext = await browser.newContext({ permissions: ['geolocation'], geolocation: { latitude: -13.1588, longitude: -74.2239 } });
  const otherPage = await otherContext.newPage();
  await login(otherPage, segundoRepartidor.email);
  await otherPage.getByRole('button', { name: 'Marcar llegada' }).click();
  await otherPage.getByRole('button', { name: 'Reportar incidencia' }).click();
  await otherPage.getByLabel('Tipo de incidencia').selectOption({ label: tipoCancelacion });
  await expect(otherPage.getByText(/Se cancelará el pedido completo/i)).toBeVisible();
  await otherPage.getByPlaceholder(/Describe brevemente/).fill(motivoCancelacion);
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
  await expect(page.locator('#password')).toBeVisible();
  await expect(page.getByRole('button', { name: /generar contraseña|sugerir contraseña/i })).toHaveCount(0);
  await expectNoHorizontalPageOverflow(page);
  await page.setViewportSize({ width: 1365, height: 900 });
  await expectNoHorizontalPageOverflow(page);

  await page.goto('/login');
  // SSR inputs exist before Angular attaches the reactive form.
  await page.locator('app-login:not([ngh])').waitFor();
  await expect(page.locator('#email')).toBeVisible();
  await expect(page.locator('#password')).toBeVisible();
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
  // Wait for the managed catalog with plant stock, not the map's public catalog.
  await expect(transferProductRow.getByRole('button', { name: '+', exact: true })).toBeEnabled();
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
  await page.getByLabel('Distrito de entrega').selectOption({ label: 'San Juan Bautista' });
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
  await page.getByLabel('Distrito de entrega').selectOption({ label: 'San Juan Bautista' });
  await page.getByRole('button', { name: 'Confirmar pedido' }).click();
  await expect(page.getByText('Resumen del pedido')).toHaveCount(0);
  const ordersAfterMap = await apiGet(request, '/pedidos', supervisorToken);
  expect(ordersAfterMap).toHaveLength(2);
  const mapCreatedOrder = ordersAfterMap.find((item: any) => item.id !== order.id);
  expect(mapCreatedOrder?.estadoAsignacion).toBeTruthy();
  expect(mapCreatedOrder?.repartidorId || mapCreatedOrder?.entregasParciales?.length).toBeTruthy();

  await page.getByRole('button', { name: 'Kardex', exact: true }).click();
  const primaryVehicle = (await apiGet(request, '/vehiculos', supervisorToken)).find((item: any) => item.id === vehicleId);
  const plantTransferRow = page.locator('tr').filter({ hasText: 'Carga de planta a veh' }).filter({ hasText: primaryVehicle.placa }).first();
  await expect(plantTransferRow).toBeVisible();
  await expect(plantTransferRow).toContainText(primaryVehicle.tipo);
  expect(order.numeroComercial).toBeTruthy();
  await expect(page.locator('tr').filter({ hasText: order.numeroComercial }).first()).toBeVisible();
  await expect(page.getByText('Supervisor E2E stock entry', { exact: true }).first()).toBeVisible();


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

test('turno concilia una parte en efectivo, una devolución y una diferencia sin duplicar movimientos', async ({ page, request }) => {
  test.setTimeout(90_000);
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const supervisor = await signIn(request, seed.users.supervisor.email);
  const parte = order.entregasParciales[0];
  const driver = seed.users.drivers.find(d => d.repartidorId === parte.repartidorId)!;
  const driverToken = await signIn(request, driver.email);
  const cliente = await signIn(request, seed.users.clients[0].email);
  const fecha = new Intl.DateTimeFormat('sv-SE', { timeZone: 'America/Lima' }).format(new Date());
  const params = new URLSearchParams({ fecha, repartidorId: parte.repartidorId, vehiculoId: parte.vehiculoId });
  const turnoPath = `/operaciones/turno?${params}`;
  const adminHeaders = { authorization: `Bearer ${adminToken}` };
  const supervisorHeaders = { authorization: `Bearer ${supervisor}` };
  const driverHeaders = { authorization: `Bearer ${driverToken}` };
  const carga = await request.post(`${apiOrigin}/vehiculos/${parte.vehiculoId}/stock/carga`, {
    headers: supervisorHeaders, data: { productoId: seed.product.id, cantidad: 3, motivo: 'Carga prueba turno', operacionId: 'carga-turno-e2e-001' },
  });
  expect(carga.status(), await carga.text()).toBe(201);
  const incidencia = await request.post(apiOrigin + '/incidencias', {
    headers: driverHeaders,
    data: { pedidoId: order.id, tipo: 'TRAFICO', descripcion: 'Incidencia ficticia para verificar restauración.', idempotencyKey: 'turno-incidencia-e2e' },
  });
  expect(incidencia.status(), await incidencia.text()).toBe(201);
  const confirmacion = await request.patch(`${apiOrigin}/pedidos/${order.id}/entregas/${parte.id}/confirmar`, { headers: driverHeaders });
  expect(confirmacion.ok(), await confirmacion.text()).toBeTruthy();
  const devolucion = await request.post(`${apiOrigin}/vehiculos/${parte.vehiculoId}/stock/devolucion`, {
    headers: supervisorHeaders, data: { productoId: seed.product.id, cantidad: 1, motivo: 'Devolución prueba turno', operacionId: 'devolucion-turno-e2e-001' },
  });
  expect(devolucion.status(), await devolucion.text()).toBe(201);
  const actual = await apiGet(request, `/pedidos/${order.id}`, adminToken);
  expect(actual.estado).not.toBe('ENTREGADO');
  const entrega = actual.entregasParciales.find((e: any) => e.id === parte.id);
  const entregado = entrega.productos[0].cantidadEntregada;
  expect(entregado).toBeGreaterThan(0);
  const previo = await apiGet(request, turnoPath, supervisor);
  const stock = previo.stock.find((s: any) => s.productoId === seed.product.id);
  expect(stock.entregado).toBe(entregado);
  expect(stock.devuelto).toBe(1);
  expect(stock.cargado).toBeGreaterThanOrEqual(3);
  expect(stock.esperado).toBe(2);
  expect(previo.efectivoEsperado).toBe(entregado * seed.product.unitPrice);
  const historialPath = `/operaciones/pedidos/${order.id}/historial`;
  const historial = await apiGet(request, historialPath, adminToken);
  expect(historial).toEqual(expect.arrayContaining([
    expect.objectContaining({ tipo: 'Entrega · ENTREGADA', referencia: parte.id }),
    expect.objectContaining({ tipo: 'Stock · SALIDA' }),
    expect.objectContaining({ tipo: 'Efectivo esperado', referencia: parte.id }),
  ]));
  const calidad = await apiGet(request, `/operaciones/calidad-eta?desde=${fecha}&hasta=${fecha}`, supervisor);
  expect(calidad.some((fila: any) => fila.entregas === 1 && fila.estimado > 0 && fila.real >= 0)).toBeTruthy();
  for (const token of [driverToken, cliente]) {
    const headers = { authorization: `Bearer ${token}` };
    expect((await request.get(apiOrigin + historialPath, { headers })).status()).toBe(403);
    expect((await request.put(apiOrigin + turnoPath, { headers, data: { efectivo: 1, stock: {} } })).status()).toBe(403);
  }
  const declaracion = { efectivo: previo.efectivoEsperado - 1, stock: { [seed.product.id]: stock.esperado + 1 }, observacion: 'Diferencia ficticia' };
  const antes = (await firestoreCollection(request, 'kardex')).length;
  const respuestas = await Promise.all([supervisorHeaders, adminHeaders].map(headers =>
    request.put(apiOrigin + turnoPath, { headers, data: declaracion })));
  for (const respuesta of respuestas) expect(respuesta.ok(), await respuesta.text()).toBeTruthy();
  const cierres = await Promise.all(respuestas.map(respuesta => respuesta.json()));
  expect(cierres[0]).toEqual(cierres[1]);
  expect(cierres[0].diferencia).toBe(-1);
  expect(cierres[0].stock.find((s: any) => s.productoId === seed.product.id).diferencia).toBe(1);
  expect((await request.put(apiOrigin + turnoPath, { headers: supervisorHeaders,
    data: { ...declaracion, efectivo: declaracion.efectivo - 1 } })).status()).toBe(409);
  expect((await firestoreCollection(request, 'kardex')).length).toBe(antes);
  expect((await firestoreCollection(request, 'cierresTurno'))).toHaveLength(1);
});

test('turno descubre vehículos por fecha y muestra un cierre pasado sin inventar declaración', async ({ page, request }) => {
  const supervisor = await signIn(request, seed.users.supervisor.email);
  const driver = seed.users.drivers[0];
  const fecha = new Intl.DateTimeFormat('sv-SE', { timeZone: 'America/Lima' }).format(new Date());
  const ayerDate = new Date(`${fecha}T12:00:00-05:00`);
  ayerDate.setDate(ayerDate.getDate() - 1);
  const ayer = new Intl.DateTimeFormat('sv-SE', { timeZone: 'America/Lima' }).format(ayerDate);

  const uno = await apiGet(request, `/operaciones/turno/vehiculos?fecha=${fecha}&repartidorId=${driver.repartidorId}`, supervisor);
  expect(uno).toEqual([driver.vehiculoId]);
  const vehiculoHistorico = 'vehiculo-multiple-e2e';
  await firestoreWrite(request, 'kardex', 'movimiento-multiple-e2e', {
    productoId: { stringValue: seed.product.id }, tipoMovimiento: { stringValue: 'ENTRADA' }, cantidad: { integerValue: '1' },
    creadoEn: { timestampValue: `${fecha}T18:00:00.000Z` }, repartidorId: { stringValue: driver.repartidorId },
    vehiculoId: { stringValue: vehiculoHistorico }, ubicacionId: { stringValue: vehiculoHistorico }, ubicacionTipo: { stringValue: 'MOTO' },
  });
  const multiples = await apiGet(request, `/operaciones/turno/vehiculos?fecha=${fecha}&repartidorId=${driver.repartidorId}`, supervisor);
  expect(multiples).toEqual([driver.vehiculoId, vehiculoHistorico].sort());

  const pastVehicle = seed.users.drivers[1].vehiculoId;
  await firestoreWrite(request, 'cierresTurno', closureTurnId(ayer, driver.repartidorId, pastVehicle), {
    fecha: { stringValue: ayer }, repartidorId: { stringValue: driver.repartidorId }, vehiculoId: { stringValue: pastVehicle },
    stock: { arrayValue: { values: [{ mapValue: { fields: {
      productoId: { stringValue: seed.product.id }, inicial: { integerValue: '0' }, cargado: { integerValue: '0' },
      entregado: { integerValue: '0' }, devuelto: { integerValue: '0' }, otrosCambios: { integerValue: '0' },
      esperado: { integerValue: '40' }, declarado: { nullValue: null },
    } } }] } },
    efectivoEsperado: { stringValue: '15.00' }, efectivoDeclarado: { stringValue: '10.00' },
    cobrosPorVerificar: { integerValue: '0' }, observacion: { stringValue: 'Cierre histórico ficticio' },
    revisadoPor: { stringValue: seed.users.supervisor.id }, revisadoEn: { timestampValue: `${ayer}T20:00:00.000Z` },
  });
  expect(await apiGet(request, `/operaciones/turno/vehiculos?fecha=${ayer}&repartidorId=${driver.repartidorId}`, supervisor)).toEqual([pastVehicle]);
  const pasado = await apiGet(request, `/operaciones/turno?fecha=${ayer}&repartidorId=${driver.repartidorId}&vehiculoId=${pastVehicle}`, supervisor);
  expect(pasado.stock[0].esperado).toBe(40);
  expect(pasado.stock[0]).not.toHaveProperty('declarado');
  expect(pasado.stock[0]).not.toHaveProperty('diferencia');
  expect(pasado.efectivoEsperado).toBe(15);
  expect(pasado.efectivoDeclarado).toBe(10);

  await login(page, seed.users.supervisor.email);
  await page.goto('/supervisor');
  await page.getByRole('button', { name: 'Seguimiento', exact: true }).click();
  await expect(page.getByText('Conciliación de turno')).toBeVisible();
  await page.locator('input[name="fecha"]').fill(fecha);
  await page.locator('select[name="repartidor"]').selectOption(driver.repartidorId);
  await expect.poll(() => page.locator('select[name="vehiculo"] option').count()).toBe(3);
  await expect(page.locator('select[name="vehiculo"]')).toHaveValue('');
  await page.locator('select[name="vehiculo"]').selectOption(driver.vehiculoId);
  await expect(page.locator('input[name="efectivo"]')).toBeVisible();
  const conteos = page.getByRole('spinbutton', { name: /Stock declarado/ });
  expect(await conteos.count()).toBeGreaterThan(0);
  for (let i = 0; i < await conteos.count(); i += 1) await conteos.nth(i).fill('0');
  const filaProducto = page.locator('tr').filter({ hasText: seed.product.name }).first();
  await expect(filaProducto.locator('td').nth(8)).toHaveText('-20');
  await page.locator('input[name="efectivo"]').fill('0');
  await page.locator('textarea[name="observacion"]').fill('Conteo cero de prueba local');
  await page.getByRole('button', { name: 'Registrar cierre' }).click();
  await expect(page.getByText('0.00 declarados')).toBeVisible();

  await page.locator('input[name="fecha"]').fill(ayer);
  await expect.poll(() => page.locator('select[name="vehiculo"] option').count()).toBe(2);
  await expect(page.locator('select[name="vehiculo"]')).toHaveValue(pastVehicle);
  await page.locator('select[name="vehiculo"]').selectOption(pastVehicle);
  await expect(page.getByText('Sin declaración', { exact: true })).toBeVisible();
  await expect(page.getByText(/Faltante S\/ 5,00|Faltante S\/ 5\.00/)).toBeVisible();
});

test('alertas operativas detectan falla de motor, espera de ruta y vencimiento sin duplicarse', async ({ request }) => {
  test.skip(process.env.OLITRACK_VALHALLA_SIMULADO !== '1' || process.env.OLITRACK_ALERTAS_E2E !== '1',
    'Requiere Valhalla simulado y umbrales de prueba habilitados.');
  test.setTimeout(90_000);
  const client = await signIn(request, seed.users.clients[0].email);
  const supervisor = await signIn(request, seed.users.supervisor.email);
  const fake = 'http://127.0.0.1:8002/__pruebas';
  const crear = (latitud: number) => request.post(apiOrigin + '/pedidos', {
    headers: { authorization: `Bearer ${client}` }, data: {
      direccionEntrega: 'Destino de alertas ficticio', ubicacionEntrega: { latitud, longitud: -74.221 },
      metodoPago: 'EFECTIVO', productos: [{ productoId: seed.product.id, cantidad: 2 }],
    },
  });
  const first = await crear(-13.150);
  expect(first.ok(), await first.text()).toBeTruthy();
  const activa = await first.json();
  await expect.poll(async () => (await apiGet(request, `/pedidos/${activa.id}`, supervisor)).estado).toBe('EN_CAMINO');
  const haceDosHoras = new Date(Date.now() - 7200000).toISOString();
  const firestore = 'http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents';
  const fechaAntigua = await request.patch(`${firestore}/pedidos/${activa.id}?updateMask.fieldPaths=asignadoEn&updateMask.fieldPaths=historialEstados`, {
    headers: { authorization: 'Bearer owner' }, data: { fields: {
      asignadoEn: { timestampValue: haceDosHoras },
      historialEstados: { arrayValue: { values: [{ mapValue: { fields: {
        fecha: { timestampValue: haceDosHoras }, estado: { stringValue: 'EN_CAMINO' },
      } } }] } },
    } },
  });
  expect(fechaAntigua.ok(), await fechaAntigua.text()).toBeTruthy();
  try {
    expect((await request.post(fake + '/abajo')).ok()).toBeTruthy();
    const second = await crear(-13.155);
    expect(second.ok(), await second.text()).toBeTruthy();
    expect(await second.json()).toMatchObject({ estadoAsignacion: 'ESPERANDO_RUTA',
      codigoMotivoAsignacion: 'ROUTING_NO_DISPONIBLE' });
    let alertas: any[] = [];
    await expect.poll(async () => {
      alertas = await apiGet(request, '/operaciones/alertas', supervisor);
      return alertas.map(a => a.tipo).sort();
    }, { timeout: 20_000 }).toEqual(['ENTREGA_ACTIVA_VENCIDA', 'PEDIDOS_ESPERANDO_RUTA', 'VALHALLA_NO_DISPONIBLE']);
    expect(await apiGet(request, '/operaciones/alertas', supervisor)).toEqual(alertas);
    expect(await firestoreCollection(request, 'alertasOperativas')).toHaveLength(3);
  } finally {
    await request.post(fake + '/arriba');
  }
  await expect.poll(async () => (await apiGet(request, '/operaciones/alertas', supervisor))
    .some((a: any) => a.tipo === 'VALHALLA_NO_DISPONIBLE'), { timeout: 20_000 }).toBe(false);
});

test('a freshly assigned HATCHBACK appears in an open driver session and access follows reassignment', async ({ browser, request }) => {
  test.setTimeout(150_000);
  const adminToken = await signIn(request, seed.users.admin.email);
  const firstDriver = seed.users.drivers[0];
  const secondDriver = seed.users.drivers[1];
  const firstPage = await browser.newPage();
  await login(firstPage, firstDriver.email);
  await expect(firstPage.getByRole('heading', { name: /Mi veh.*Moto E2E 1/ })).toBeVisible();
  const secondPage = await browser.newPage();
  await login(secondPage, secondDriver.email);
  await expect(secondPage.getByRole('heading', { name: /Mi veh.*Moto E2E 2/ })).toBeVisible();

  const adminPage = await browser.newPage();
  await login(adminPage, seed.users.admin.email);
  await adminPage.getByRole('button', { name: /Veh/ }).click();
  const originalFirst = adminPage.locator('app-vehicles-management article').filter({ hasText: 'Moto E2E 1' }).last();
  const firstDialog = adminPage.waitForEvent('dialog').then(dialog => dialog.accept('Reasignación de prueba E2E'));
  await originalFirst.getByRole('button', { name: 'Desasignar', exact: true }).click();
  await firstDialog;
  const firstToken = await signIn(request, firstDriver.email);
  await expect.poll(async () => (await apiGet(request, '/repartidores/me', firstToken)).vehiculoId).toBeFalsy();
  expect((await request.get(`${apiOrigin}/vehiculos/${firstDriver.vehiculoId}/stock`, {
    headers: { authorization: `Bearer ${firstToken}` },
  })).status()).toBe(403);

  await adminPage.getByRole('button', { name: /Agregar veh/ }).click();
  const plate = `E2E-${Date.now().toString().slice(-6)}`;
  await adminPage.getByLabel('Placa *').fill(plate);
  await adminPage.getByLabel('Tipo').selectOption('HATCHBACK');
  await adminPage.getByLabel('Estado').selectOption('DISPONIBLE');
  await adminPage.getByRole('button', { name: 'Guardar', exact: true }).click();
  const newVehicle = adminPage.locator('app-vehicles-management article').filter({ hasText: plate }).last();
  await expect(newVehicle).toBeVisible();
  await newVehicle.getByRole('button', { name: 'Asignar conductor', exact: true }).click();
  await expect(adminPage.getByText('Selecciona un repartidor activo sin vehículo asignado.')).toBeVisible();
  await expect(adminPage.getByPlaceholder('Buscar por nombre, correo o teléfono')).toBeVisible();
  await expect(adminPage.getByPlaceholder('Motivo del cambio')).toBeVisible();
  const driverSearch = adminPage.getByPlaceholder('Buscar por nombre, correo o teléfono');
  await driverSearch.fill('no-existe-e2e');
  await expect(adminPage.getByText('No hay repartidores que coincidan con la búsqueda.', { exact: true })).toBeVisible();
  await driverSearch.fill('');
  await adminPage.getByRole('button').filter({ hasText: firstDriver.email }).click();
  await adminPage.getByRole('button', { name: 'Confirmar', exact: true }).click();

  let assigned: any;
  await expect.poll(async () => {
    const vehicles = await apiGet(request, '/vehiculos', adminToken);
    assigned = vehicles.find((vehicle: any) => vehicle.placa === plate);
    return assigned?.repartidorId;
  }).toBe(firstDriver.repartidorId);
  expect(assigned).toMatchObject({ tipo: 'HATCHBACK', estadoOperativo: 'DISPONIBLE' });
  await originalFirst.getByRole('button', { name: 'Asignar conductor', exact: true }).click();
  await expect(adminPage.getByText('No hay repartidores disponibles para asignar.', { exact: true })).toBeVisible();
  await adminPage.getByRole('button', { name: 'Cancelar', exact: true }).click();
  await expect.poll(async () => (await apiGet(request, '/repartidores/me', firstToken)).vehiculoId).toBe(assigned.id);
  expect(assigned.id).not.toBe(firstDriver.userId);
  const assignedProfile = await apiGet(request, '/repartidores/me', firstToken);
  expect(assignedProfile.vehiculoId).toBe(assigned.id);
  const stockLoad = await request.post(`${apiOrigin}/vehiculos/${assigned.id}/stock/carga`, {
    headers: { authorization: `Bearer ${adminToken}` },
    data: { operacionId: `e2e-hatchback-${Date.now()}`, productos: [{ productoId: seed.product.id, cantidad: 8 }], motivo: 'Prueba ficticia de vista asignada' },
  });
  expect(stockLoad.ok(), await stockLoad.text()).toBeTruthy();
  await firstPage.getByRole('button', { name: 'Actualizar', exact: true }).click();
  await expect(firstPage.getByRole('heading', { name: new RegExp('Mi veh.*' + plate) })).toBeVisible();
  await expect(firstPage.getByText(new RegExp('Tipo: HATCHBACK.*Placa: ' + plate))).toBeVisible();
  await expect(firstPage.getByText(/Estado operativo: DISPONIBLE/)).toBeVisible();
  await expect(firstPage.getByText(/Disponible: 8/)).toBeVisible();
  const driverStock = await request.get(`${apiOrigin}/vehiculos/${assigned.id}/stock`, {
    headers: { authorization: `Bearer ${firstToken}` },
  });
  expect(driverStock.ok(), await driverStock.text()).toBeTruthy();
  expect((await driverStock.json()).find((item: any) => item.productoId === seed.product.id)?.disponible).toBe(8);
  await adminPage.getByRole('button', { name: /Kardex/ }).click();
  const hatchbackTransferRow = adminPage.locator('tr').filter({ hasText: 'Prueba ficticia de vista asignada' }).filter({ hasText: plate }).first();
  await expect(hatchbackTransferRow).toBeVisible();
  await expect(hatchbackTransferRow).toContainText('HATCHBACK');
  await adminPage.getByRole('button', { name: /Veh/ }).click();
  const saleButton = firstPage.getByRole('button', { name: '+ Nueva venta libre', exact: true });
  await expect(saleButton).toBeEnabled();
  await saleButton.click();
  const saleDialog = firstPage.getByRole('dialog').filter({ hasText: 'Nueva venta' });
  await saleDialog.locator('input[type="number"]').fill('1');
  await saleDialog.getByRole('button', { name: 'Confirmar venta', exact: true }).click();
  await expect.poll(async () => (await apiGet(request, '/ventas-libres/mis-ventas', firstToken)).length).toBe(1);
  const sale = (await apiGet(request, '/ventas-libres/mis-ventas', firstToken))[0];
  expect(sale).toMatchObject({ vehiculoId: assigned.id, productoId: seed.product.id, cantidad: 1, total: 10 });
  await expect(firstPage.getByText(/Disponible: 7/)).toBeVisible();
  await firstPage.reload();
  await expect(firstPage.getByRole('heading', { name: new RegExp('Mi veh.*' + plate) })).toBeVisible();

  const originalSecond = adminPage.locator('app-vehicles-management article').filter({ hasText: 'Moto E2E 2' }).last();
  const secondDialog = adminPage.waitForEvent('dialog').then(dialog => dialog.accept('Preparar cambio de conductor E2E'));
  await originalSecond.getByRole('button', { name: 'Desasignar', exact: true }).click();
  await secondDialog;
  const secondToken = await signIn(request, secondDriver.email);
  await expect.poll(async () => (await apiGet(request, '/repartidores/me', secondToken)).vehiculoId).toBeFalsy();
  const newVehicleAfterRefresh = adminPage.locator('app-vehicles-management article').filter({ hasText: plate }).last();
  await newVehicleAfterRefresh.getByRole('button', { name: 'Cambiar conductor', exact: true }).click();
  await adminPage.getByRole('button').filter({ hasText: secondDriver.email }).click();
  await adminPage.getByRole('button', { name: 'Confirmar', exact: true }).click();
  await secondPage.getByRole('button', { name: 'Actualizar', exact: true }).click();
  await expect(secondPage.getByRole('heading', { name: new RegExp('Mi veh.*' + plate) })).toBeVisible();
  expect((await request.get(`${apiOrigin}/vehiculos/${assigned.id}/stock`, {
    headers: { authorization: `Bearer ${firstToken}` },
  })).status()).toBe(403);
  expect((await request.get(`${apiOrigin}/vehiculos/${assigned.id}/stock`, {
    headers: { authorization: `Bearer ${secondToken}` },
  })).status()).toBe(200);

  const finalVehicleCard = adminPage.locator('app-vehicles-management article').filter({ hasText: plate }).last();
  const finalDialog = adminPage.waitForEvent('dialog').then(dialog => dialog.accept('Desasignación final E2E'));
  await finalVehicleCard.getByRole('button', { name: 'Desasignar', exact: true }).click();
  await finalDialog;
  await expect.poll(async () => (await apiGet(request, '/repartidores/me', secondToken)).vehiculoId).toBeFalsy();
  await secondPage.getByRole('button', { name: 'Actualizar', exact: true }).click();
  await expect(secondPage.getByText(/No tienes un veh.*asignado/)).toBeVisible();
  expect((await request.get(`${apiOrigin}/vehiculos/${assigned.id}/stock`, {
    headers: { authorization: `Bearer ${secondToken}` },
  })).status()).toBe(403);
  await Promise.all([firstPage.close(), secondPage.close(), adminPage.close()]);
});

test('offline confirmation fails clearly; legacy confirmation and incident drafts remain manageable', async ({ page, browser, request }) => {
  test.setTimeout(90_000);
  await createFiftyBagOrder(page);
  const { order, adminToken } = await loadAdminOrder(request);
  const [primera, segunda] = order.entregasParciales;
  for (const [indice, parte] of [primera, segunda].entries()) {
    const driver = seed.users.drivers.find(d => d.repartidorId === parte.repartidorId)!;
    const context = await browser.newContext();
    const p = await context.newPage();
    await login(p, driver.email);
    const confirmar = p.getByRole('button', { name: 'Confirmar entrega', exact: true });
    await expect(confirmar).toBeVisible();
    await context.setOffline(true);
    if (indice === 0) {
      await confirmar.click();
      const confirmationError = p.locator('[role="alert"]').filter({ hasText: 'No se confirmó la entrega' });
      await expect(confirmationError).toContainText('No se confirmó la entrega');
      await expect(confirmationError).toContainText('no se registró el cobro');
      await expect(p.getByText('Confirmación de entrega', { exact: true })).toHaveCount(0);
      const current = await apiGet(request, '/pedidos/' + order.id, adminToken);
      expect(current.entregasParciales.find((item: any) => item.id === parte.id)?.estado).toBe('EN_CAMINO');
      const ledger = await apiGet(request, '/inventario/producto/' + seed.product.id + '/kardex', adminToken);
      expect(ledger.filter((move: any) => move.entregaId === parte.id && move.tipoMovimiento === 'SALIDA')).toHaveLength(0);
    } else {
      await p.getByRole('button', { name: 'Reportar incidencia', exact: true }).click();
      await p.getByLabel('Tipo de incidencia').selectOption({ label: 'Cliente ausente' });
      await p.getByPlaceholder(/Describe brevemente/).fill('Cliente ausente (borrador ficticio)');
      await p.getByRole('button', { name: 'Guardar incidencia como borrador' }).click();
      const token = await signIn(request, driver.email);
      const cierre = await request.patch(`${apiOrigin}/pedidos/${order.id}/entregas/${parte.id}/confirmar`,
        { headers: { authorization: `Bearer ${token}` } });
      expect(cierre.ok(), await cierre.text()).toBeTruthy();
    }
    if (indice === 1) await expect(p.getByText('Pendiente de sincronizar', { exact: true })).toBeVisible();
    await context.setOffline(false);
    if (indice === 0) {
      // Historical confirmation drafts remain manageable after the button is removed.
      await p.evaluate(({ key, draft }) => localStorage.setItem(key, JSON.stringify([draft])), {
        key: 'olitrack-borradores-v1:' + driver.userId,
        draft: { id: 'confirmar:' + order.id + ':' + parte.id, pedidoId: order.id, numero: order.numero,
          entregaId: parte.id, asignadoEn: parte.asignadoEn, repartidorId: parte.repartidorId,
          accion: { tipo: 'CONFIRMAR' }, estado: 'PENDIENTE' },
      });
      await p.reload();
      await expect(p.getByText('Enviado', { exact: true })).toBeVisible({ timeout: 15_000 });
    } else {
      await expect(p.getByText('Requiere revisión', { exact: true })).toBeVisible({ timeout: 15_000 });
    }
    await context.close();
  }
  const final = await apiGet(request, `/pedidos/${order.id}`, adminToken);
  expect(final.estado).toBe('ENTREGADO');
  expect(await apiGet(request, `/incidencias/pedido/${order.id}`, adminToken)).toHaveLength(0);
  const kardex = await apiGet(request, `/inventario/producto/${seed.product.id}/kardex`, adminToken);
  for (const parte of [primera, segunda]) {
    expect(kardex.filter((m: any) => m.entregaId === parte.id && m.tipoMovimiento === 'SALIDA')).toHaveLength(1);
  }
});


test('reservaciones se activan al llegar la ventana, planifican una o varias motos y son idempotentes', async ({ request }) => {
  const client = seed.users.clients[0];
  const clientToken = await signIn(request, client.email);
  const adminToken = await signIn(request, seed.users.admin.email);
  const futureDate = (() => {
    const now = new Date();
    const local = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima', year: 'numeric', month: '2-digit', day: '2-digit' }).format(now);
    const tomorrow = new Date(`${local}T12:00:00-05:00`); tomorrow.setDate(tomorrow.getDate() + 1);
    return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima', year: 'numeric', month: '2-digit', day: '2-digit' }).format(tomorrow);
  })();
  const beforeWindow = new Date(`${futureDate}T11:00:00-05:00`).toISOString();
  const inWindow = new Date(`${futureDate}T11:40:00-05:00`).toISOString();
  const createReservation = async (key: string, productId: string, quantity: number) => {
    const response = await request.post(`${apiOrigin}/reservaciones-pedido`, {
      headers: { authorization: `Bearer ${clientToken}` },
      data: { idempotencyKey: key, fechaEntrega: futureDate, horaEntrega: '12:30', metodoPago: 'EFECTIVO', distritoEntrega: 'San Juan Bautista', productos: [{ productoId: productId, cantidad: quantity }] },
    });
    expect(response.status(), await response.text()).toBe(201);
    return response.json();
  };
  const activate = async (id: string, at: string) => request.post(`${apiOrigin}/reservaciones-pedido/test/activar?id=${encodeURIComponent(id)}&ahora=${encodeURIComponent(at)}`, {
    headers: { authorization: `Bearer ${adminToken}` },
  });
  const inventoryReservations = () => firestoreCollection(request, 'reservasStock');

  // A reservation is only a schedule before the preparation margin; it has no order/reservation movement.
  const ordersBeforeSchedule = await firestoreCollection(request, 'pedidos');
  const stockReservationsBefore = await inventoryReservations();
  const kardexBeforeSchedule = await firestoreCollection(request, 'kardex');
  const vehicleMovesBeforeSchedule = await firestoreCollection(request, 'movimientosInventarioVehiculos');
  const scheduledOnly = await createReservation('activation-before-window', seed.product.id, 1);
  expect(scheduledOnly.estado).toBe('PROGRAMADA');
  expect(await firestoreCollection(request, 'pedidos')).toHaveLength(ordersBeforeSchedule.length);
  expect(await inventoryReservations()).toHaveLength(stockReservationsBefore.length);
  expect(await firestoreCollection(request, 'kardex')).toHaveLength(kardexBeforeSchedule.length);
  expect(await firestoreCollection(request, 'movimientosInventarioVehiculos')).toHaveLength(vehicleMovesBeforeSchedule.length);
  const forbiddenActivation = await request.post(`${apiOrigin}/reservaciones-pedido/test/activar?id=${encodeURIComponent(scheduledOnly.id)}&ahora=${encodeURIComponent(inWindow)}`, {
    headers: { authorization: `Bearer ${clientToken}` },
  });
  expect(forbiddenActivation.status()).toBe(403);
  const before = await activate(scheduledOnly.id, beforeWindow);
  expect(before.status(), await before.text()).toBe(200);
  expect((await apiGet(request, '/reservaciones-pedido/mias', clientToken)).find((x: any) => x.id === scheduledOnly.id).estado).toBe('PROGRAMADA');
  expect(await inventoryReservations()).toHaveLength(stockReservationsBefore.length);
  const canceled = await request.patch(`${apiOrigin}/reservaciones-pedido/${scheduledOnly.id}/cancelar`, { headers: { authorization: `Bearer ${clientToken}` }, data: {} });
  expect(canceled.status(), await canceled.text()).toBe(200);
  expect((await canceled.json()).estado).toBe('CANCELADA');
  expect(await firestoreCollection(request, 'pedidos')).toHaveLength(0);

  // A single vehicle can fulfil a smaller reservation; cancel through the ordinary order flow and release its reserve.
  const oneVehicle = await createReservation('activation-one-vehicle', seed.cashSplitProduct.id, 3);
  const singleActivation = await activate(oneVehicle.id, inWindow);
  expect(singleActivation.status(), await singleActivation.text()).toBe(200);
  const single = (await apiGet(request, '/reservaciones-pedido', adminToken)).find((x: any) => x.id === oneVehicle.id);
  expect(single.estado).toBe('ACTIVADA'); expect(single.numeroPedido).toMatch(/^PED-/);
  const singleOrder = await apiGet(request, `/pedidos/${single.pedidoId}`, adminToken);
  expect(singleOrder.repartidorId).toBeTruthy();
  expect(singleOrder.modalidadReparto).not.toBe('MULTIPLE');
  const singleVehicleId = seed.users.drivers.find((driver: any) => driver.repartidorId === singleOrder.repartidorId).vehiculoId;
  const singleVehicleStock = await apiGet(request, `/vehiculos/${singleVehicleId}/stock`, adminToken);
  expect(singleVehicleStock.find((item: any) => item.productoId === seed.cashSplitProduct.id).reservado).toBe(3);
  const canceledAfterActivation = await request.patch(`${apiOrigin}/reservaciones-pedido/${oneVehicle.id}/cancelar`, { headers: { authorization: `Bearer ${clientToken}` }, data: {} });
  expect(canceledAfterActivation.status(), await canceledAfterActivation.text()).toBe(200);
  expect((await canceledAfterActivation.json()).estado).toBe('CANCELADA');
  const canceledOrder = await apiGet(request, `/pedidos/${single.pedidoId}`, adminToken);
  expect(canceledOrder.estado).toBe('CANCELADO');
  const releasedSingleStock = await apiGet(request, `/vehiculos/${singleVehicleId}/stock`, adminToken);
  expect(releasedSingleStock.find((item: any) => item.productoId === seed.cashSplitProduct.id).reservado).toBe(0);
  const singleReleaseMoves = (await firestoreCollection(request, 'kardex')).filter((move: any) =>
    move.fields?.pedidoId?.stringValue === single.pedidoId && move.fields?.tipoMovimiento?.stringValue === 'LIBERACION_RESERVA');
  expect(singleReleaseMoves).toHaveLength(1);

  // 20 + 30 units are distributed into one commercial order with two deliveries.
  const splitReservation = await createReservation('activation-split-20-30', seed.product.id, 50);
  const concurrent = await Promise.all([activate(splitReservation.id, inWindow), activate(splitReservation.id, inWindow)]);
  for (const response of concurrent) expect(response.status(), await response.text()).toBe(200);
  const split = (await apiGet(request, '/reservaciones-pedido', adminToken)).find((x: any) => x.id === splitReservation.id);
  expect(split.estado, JSON.stringify(split)).toBe('ACTIVADA'); expect(split.numeroPedido).toMatch(/^PED-/);
  expect(split.distritoEntrega).toBe('San Juan Bautista');
  const splitOrder = await apiGet(request, `/pedidos/${split.pedidoId}`, adminToken);
  expect(splitOrder.distritoEntrega).toBe('San Juan Bautista');
  expect(new Date(splitOrder.entregaProgramadaEn).toISOString()).toBe(new Date(`${futureDate}T12:30:00-05:00`).toISOString());
  expect(splitOrder.modalidadReparto).toBe('MULTIPLE');
  expect(splitOrder.entregasParciales).toHaveLength(2);
  expect(splitOrder.entregasParciales.map((d: any) => d.productos[0].cantidadAsignada).sort((a: number, b: number) => a - b)).toEqual([20, 30]);
  expect((await apiGet(request, '/pedidos', adminToken)).filter((p: any) => p.id === split.pedidoId)).toHaveLength(1);
  const splitReservationMoves = (await firestoreCollection(request, 'kardex')).filter((move: any) =>
    move.fields?.pedidoId?.stringValue === split.pedidoId && move.fields?.tipoMovimiento?.stringValue === 'RESERVA');
  expect(splitReservationMoves).toHaveLength(2);
  expect(new Set(splitReservationMoves.map((move: any) => move.fields?.entregaId?.stringValue)).size).toBe(2);
  for (let index = 0; index < seed.users.drivers.length; index++) {
    const driver = seed.users.drivers[index];
    const token = await signIn(request, driver.email);
    const ownOrders = await apiGet(request, '/pedidos/mis-entregas', token);
    const ownOrder = ownOrders.find((item: any) => item.id === split.pedidoId);
    expect(ownOrder, `La entrega del pedido ${split.numeroPedido} no aparece para ${driver.email}`).toBeTruthy();
    const ownPart = ownOrder.entregasParciales.find((part: any) => part.repartidorId === driver.repartidorId);
    expect(ownPart).toBeTruthy();
    expect(ownPart.productos[0].cantidadAsignada).toBe(seed.vehicleQuantities[index]);
    const ownStock = await apiGet(request, `/vehiculos/${driver.vehiculoId}/stock`, adminToken);
    expect(ownStock.find((item: any) => item.productoId === seed.product.id).reservado).toBe(seed.vehicleQuantities[index]);
  }
  for (const part of splitOrder.entregasParciales) {
    const driver = seed.users.drivers.find(candidate => candidate.repartidorId === part.repartidorId)!;
    const token = await signIn(request, driver.email);
    for (const action of ['llegada', 'confirmar']) {
      const response = await request.patch(`${apiOrigin}/pedidos/${splitOrder.id}/entregas/${part.id}/${action}`, {
        headers: { authorization: `Bearer ${token}` },
      });
      expect(response.ok(), await response.text()).toBeTruthy();
    }
  }
  const createdClock = new Intl.DateTimeFormat('en-GB', {
    timeZone: 'America/Lima', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  }).format(new Date(splitOrder.creadoEn));
  const localToday = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima' }).format(new Date());
  const reservationQuality = await apiGet(request, `/operaciones/calidad-eta?desde=${localToday}&hasta=${localToday}`, adminToken);
  const reservationRows = reservationQuality.filter((row: any) => row.zona === 'Zona San Juan Bautista E2E' && row.horaPedido === createdClock);
  expect(reservationRows).toHaveLength(2);

  // Insufficient combined vehicle stock never creates a partial order or leaves a partial reserve.
  const shortProductResponse = await request.post(`${apiOrigin}/productos`, { headers: { authorization: `Bearer ${adminToken}` }, data: {
    nombre: 'Producto insuficiente reservaci?n E2E', descripcion: 'Ficticio', categoria: 'HIELO', precioUnitario: 1,
    unidadMedida: 'unidad', pesoUnitarioKg: 0.25, stockInicial: 45,
  } });
  expect(shortProductResponse.status(), await shortProductResponse.text()).toBe(201);
  const shortProduct = await shortProductResponse.json();
  for (let i = 0; i < 2; i++) {
    const loaded = await request.post(`${apiOrigin}/vehiculos/${seed.users.drivers[i].vehiculoId}/stock/carga`, {
      headers: { authorization: `Bearer ${adminToken}` }, data: {
        operacionId: `reservation-short-${i}-${shortProduct.id}`, productos: [{ productoId: shortProduct.id, cantidad: i === 0 ? 20 : 25 }], motivo: 'Fixture de stock insuficiente',
      },
    });
    expect([200, 201], await loaded.text()).toContain(loaded.status());
  }
  const insufficient = await createReservation('activation-insufficient-45-50', shortProduct.id, 50);
  const kardexBeforeInsufficientActivation = await firestoreCollection(request, 'kardex');
  const noStockActivation = await activate(insufficient.id, inWindow);
  expect(noStockActivation.status(), await noStockActivation.text()).toBe(200);
  expect(await firestoreCollection(request, 'kardex')).toHaveLength(kardexBeforeInsufficientActivation.length);
  const pending = (await apiGet(request, '/reservaciones-pedido', adminToken)).find((x: any) => x.id === insufficient.id);
  expect(pending.estado).toBe('PENDIENTE_STOCK');
  expect(pending.codigoMotivoPendiente).toBe('STOCK_COMBINADO_INSUFICIENTE');
  expect(pending.motivoPendiente).toContain('stock combinado');
  expect(pending.pedidoId).toBeFalsy();
  expect((await firestoreCollection(request, 'pedidos')).some((p: any) => p.clienteId === client.clienteId && p.id === pending.pedidoId)).toBeFalsy();
  for (const driver of seed.users.drivers) {
    const stock = await apiGet(request, `/vehiculos/${driver.vehiculoId}/stock`, adminToken);
    expect(stock.find((item: any) => item.productoId === shortProduct.id).reservado).toBe(0);
  }
});

test('el scheduler activa reservaciones automáticamente al entrar en la ventana de preparación', async ({ request }) => {
  const client = seed.users.clients[0];
  const clientToken = await signIn(request, client.email);
  const adminToken = await signIn(request, seed.users.admin.email);
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());
  const deliveryDay = new Date(`${today}T12:00:00-05:00`);
  deliveryDay.setDate(deliveryDay.getDate() + 1);
  const deliveryDate = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Lima', year: 'numeric', month: '2-digit', day: '2-digit' }).format(deliveryDay);
  const at = (time: string) => new Date(`${deliveryDate}T${time}:00-05:00`).toISOString();
  const setClock = async (instant: string) => {
    const response = await request.put(`${apiOrigin}/reservaciones-pedido/test/reloj?ahora=${encodeURIComponent(instant)}`, {
      headers: { authorization: `Bearer ${adminToken}` },
    });
    expect(response.status(), await response.text()).toBe(200);
  };
  const create = async (key: string, productId: string, quantity: number) => {
    const response = await request.post(`${apiOrigin}/reservaciones-pedido`, {
      headers: { authorization: `Bearer ${clientToken}` },
      data: { idempotencyKey: key, fechaEntrega: deliveryDate, horaEntrega: '15:00', metodoPago: 'EFECTIVO', distritoEntrega: 'San Juan Bautista', productos: [{ productoId: productId, cantidad: quantity }] },
    });
    expect(response.status(), await response.text()).toBe(201);
    return response.json();
  };
  const list = async () => apiGet(request, '/reservaciones-pedido', adminToken);
  const waitForState = async (id: string, state: string) => expect.poll(async () => (await list()).find((item: any) => item.id === id)?.estado,
    { timeout: 15_000, message: `scheduler should move reservation ${id} to ${state}` }).toBe(state);
  const originalClock = new Date().toISOString();
  try {
    // Both cases are created while the clock is still before their 14:00 preparation window.
    const split = await create('scheduler-auto-split-20-30', seed.product.id, 50);
    const admin = adminToken;
    const shortProductResponse = await request.post(`${apiOrigin}/productos`, { headers: { authorization: `Bearer ${admin}` }, data: {
      nombre: 'Producto scheduler stock insuficiente', descripcion: 'Ficticio', categoria: 'HIELO', precioUnitario: 1,
      unidadMedida: 'unidad', pesoUnitarioKg: 0.25, stockInicial: 45,
    } });
    expect(shortProductResponse.status(), await shortProductResponse.text()).toBe(201);
    const shortProduct = await shortProductResponse.json();
    for (let i = 0; i < 2; i++) {
      const loaded = await request.post(`${apiOrigin}/vehiculos/${seed.users.drivers[i].vehiculoId}/stock/carga`, {
        headers: { authorization: `Bearer ${admin}` }, data: {
          operacionId: `scheduler-short-${i}-${shortProduct.id}`, productos: [{ productoId: shortProduct.id, cantidad: i === 0 ? 20 : 25 }], motivo: 'Prueba scheduler sin stock suficiente',
        },
      });
      expect([200, 201], await loaded.text()).toContain(loaded.status());
    }
    const insufficient = await create('scheduler-auto-insufficient', shortProduct.id, 50);
    const orderCountBefore = (await firestoreCollection(request, 'pedidos')).length;
    const reservesBefore = (await firestoreCollection(request, 'reservasStock')).length;
    const kardexBefore = (await firestoreCollection(request, 'kardex')).length;

    await setClock(at('13:59'));
    const before = await list();
    expect(before.find((item: any) => item.id === split.id).estado).toBe('PROGRAMADA');
    expect(before.find((item: any) => item.id === insufficient.id).estado).toBe('PROGRAMADA');
    expect(await firestoreCollection(request, 'pedidos')).toHaveLength(orderCountBefore);
    expect(await firestoreCollection(request, 'reservasStock')).toHaveLength(reservesBefore);
    expect(await firestoreCollection(request, 'kardex')).toHaveLength(kardexBefore);

    // 15:00 delivery minus the configured 60-minute margin: the real @Scheduled job sees 14:00.
    await setClock(at('14:00'));
    await waitForState(split.id, 'ACTIVADA');
    await waitForState(insufficient.id, 'PENDIENTE_STOCK');
    const all = await list();
    const active = all.find((item: any) => item.id === split.id);
    expect(active.estado).toBe('ACTIVADA');
    expect(active.pedidoId).toBeTruthy();
    expect(active.numeroPedido).toMatch(/^PED-/);
    const order = await apiGet(request, `/pedidos/${active.pedidoId}`, adminToken);
    expect(order.modalidadReparto).toBe('MULTIPLE');
    expect(order.entregasParciales).toHaveLength(2);
    expect(order.entregasParciales.map((part: any) => part.productos[0].cantidadAsignada).sort((a: number, b: number) => a - b)).toEqual([20, 30]);
    const reserveMoves = (await firestoreCollection(request, 'kardex')).filter((move: any) =>
      move.fields?.pedidoId?.stringValue === active.pedidoId && move.fields?.tipoMovimiento?.stringValue === 'RESERVA');
    expect(reserveMoves).toHaveLength(2);
    for (const driver of seed.users.drivers) {
      const ownStock = await apiGet(request, `/vehiculos/${driver.vehiculoId}/stock`, adminToken);
      const expected = seed.vehicleQuantities[seed.users.drivers.indexOf(driver)];
      expect(ownStock.find((item: any) => item.productoId === seed.product.id).reservado).toBe(expected);
    }
    const pending = all.find((item: any) => item.id === insufficient.id);
    expect(pending.codigoMotivoPendiente).toBe('STOCK_COMBINADO_INSUFICIENTE');
    expect(pending.motivoPendiente).toContain('stock combinado');
    expect(pending.pedidoId).toBeFalsy();
    for (const driver of seed.users.drivers) {
      const ownStock = await apiGet(request, `/vehiculos/${driver.vehiculoId}/stock`, adminToken);
      expect(ownStock.find((item: any) => item.productoId === shortProduct.id).reservado).toBe(0);
    }
    // Observe an additional real scheduler tick before checking idempotency again.
    const ticksAtActivation = (await apiGet(request, '/reservaciones-pedido/test/scheduler', adminToken)).ejecuciones;
    await expect.poll(async () => (await apiGet(request, '/reservaciones-pedido/test/scheduler', adminToken)).ejecuciones,
      { timeout: 5_000, message: 'the scheduled job should run again with the same reservations' }).toBeGreaterThan(ticksAtActivation);
    await waitForState(split.id, 'ACTIVADA');
    await waitForState(insufficient.id, 'PENDIENTE_STOCK');
    expect((await apiGet(request, '/pedidos', adminToken)).filter((item: any) => item.id === active.pedidoId)).toHaveLength(1);
    expect((await firestoreCollection(request, 'kardex')).filter((move: any) => move.fields?.pedidoId?.stringValue === active.pedidoId && move.fields?.tipoMovimiento?.stringValue === 'RESERVA')).toHaveLength(2);
  } finally {
    await setClock(originalClock);
  }
});


test('móvil: nuevo pedido conserva visible el pie y respeta los distritos activos', async ({ page, request }) => {
  test.setTimeout(90_000);
  await page.setViewportSize({ width: 320, height: 640 });
  const admin = await signIn(request, seed.users.admin.email);
  const cliente = await signIn(request, seed.users.clients[0].email);
  const headers = { authorization: 'Bearer ' + admin };
  const ayacucho = await request.post(apiOrigin + '/zonas', {
    headers,
    data: { nombre: 'Zona Ayacucho móvil', distrito: 'Ayacucho', costoEnvio: 0, tiempoEstimadoMinutos: 25 },
  });
  expect(ayacucho.status()).toBe(201);
  const { id: zonaAyacucho } = await ayacucho.json();
  const persona = await apiGet(request, '/clientes/me', cliente);
  const perfil = await request.put(apiOrigin + '/clientes/me', {
    headers: { authorization: 'Bearer ' + cliente },
    data: { nombreNegocio: persona.nombreNegocio, direccion: persona.direccion, distritoEntrega: 'San Juan Bautista' },
  });
  expect(perfil.ok(), await perfil.text()).toBeTruthy();
  await login(page, seed.users.supervisor.email);
  await page.getByRole('button', { name: 'Bandeja' }).click();
  const abrir = async (nombre: string) => {
    await page.locator('#cliente-pedido-supervisor').selectOption({ label: nombre });
    await page.getByRole('button', { name: '+ Crear pedido' }).click();
  };
  const dialog = page.getByRole('dialog').filter({ hasText: 'Nuevo pedido' });
  const distrito = dialog.getByLabel('Distrito de entrega');
  const confirmar = dialog.getByRole('button', { name: 'Confirmar pedido' });
  await abrir('Bodega E2E Uno');
  await expect(distrito).toHaveValue('San Juan Bautista');
  await dialog.getByRole('button', { name: 'Cancelar' }).click();
  await abrir('Bodega E2E Dos');
  await expect(distrito).toHaveValue('Ayacucho');
  await distrito.selectOption('San Juan Bautista');
  const producto = dialog.locator('article').filter({ hasText: 'Bolsa E2E 5 kg' });
  await producto.getByRole('button', { name: '+', exact: true }).click();
  await expect(confirmar).toBeInViewport({ ratio: 1 });
  const observaciones = dialog.getByLabel('Observaciones');
  await observaciones.focus();
  await page.setViewportSize({ width: 320, height: 390 });
  await observaciones.fill('Observación escrita con viewport reducido');
  await observaciones.scrollIntoViewIfNeeded();
  await expect(observaciones).toBeInViewport();
  await expect(confirmar).toBeInViewport({ ratio: 1 });
  await observaciones.blur();
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(distrito).toHaveValue('San Juan Bautista');
  const guardado = page.waitForResponse(r => r.url().includes('/pedidos/rapido/') && r.request().method() === 'POST');
  await confirmar.click();
  const respuesta = await guardado;
  expect(respuesta.ok(), await respuesta.text()).toBeTruthy();
  expect(await respuesta.json()).toMatchObject({
    distritoEntrega: 'San Juan Bautista', observaciones: 'Observación escrita con viewport reducido',
  });

  const zonas = await apiGet(request, '/zonas', admin);
  const zonaSjb = zonas.find((zona: any) => zona.distrito === 'San Juan Bautista').id;
  expect((await request.delete(apiOrigin + '/zonas/' + zonaSjb, { headers })).status()).toBe(204);
  await abrir('Bodega E2E Uno');
  await expect(distrito.locator('option')).toHaveCount(2);
  await expect(distrito).toHaveValue('');
  await expect(confirmar).toBeDisabled();
  await dialog.getByRole('button', { name: 'Cancelar' }).click();
  expect((await request.patch(apiOrigin + '/zonas/' + zonaSjb + '/reactivar', { headers })).ok()).toBeTruthy();
  expect((await request.delete(apiOrigin + '/zonas/' + zonaAyacucho, { headers })).status()).toBe(204);
  await abrir('Bodega E2E Dos');
  await expect(distrito.locator('option')).toHaveCount(2);
  await expect(distrito).toHaveValue('');
  await expect(distrito).toBeEnabled();
  await dialog.getByRole('button', { name: 'Cancelar' }).click();
  expect((await request.delete(apiOrigin + '/zonas/' + zonaSjb, { headers })).status()).toBe(204);
  await abrir('Bodega E2E Dos');
  await expect(dialog.getByText('No hay distritos de entrega habilitados')).toBeVisible();
  await expect(confirmar).toBeDisabled();
});

test('móvil: venta libre sugiere, permite buscar o vender sin cliente e impide duplicados', async ({ page, context, browser, request }) => {
  test.setTimeout(90_000);
  await page.setViewportSize({ width: 390, height: 844 });
  const conductor = seed.users.drivers[0];
  const token = await signIn(request, conductor.email);
  const headers = { authorization: 'Bearer ' + token };
  const admin = await signIn(request, seed.users.admin.email);
  const stock = async () => (await apiGet(request, '/vehiculos/' + conductor.vehiculoId + '/stock', admin))
    .find((linea: any) => linea.productoId === seed.product.id).disponible;
  const antes = await stock();
  const gps = page.waitForResponse(r => r.url().endsWith('/ubicacion') && r.request().method() === 'PUT');
  await login(page, conductor.email);
  await gps;
  const abrir = () => page.getByRole('button', { name: '+ Nueva venta libre' }).click();
  const modal = page.getByRole('dialog').filter({ hasText: 'Nueva venta' });
  const elegirProducto = () => modal.getByRole('combobox', { name: 'Producto', exact: true }).selectOption(seed.product.id);
  const confirmar = modal.getByRole('button', { name: 'Confirmar venta' });
  await abrir();
  await elegirProducto();
  await modal.getByLabel('Vender a').selectOption('registrado');
  await expect(modal.getByText(/Cliente más cercano:.*Bodega E2E Uno.*km en línea recta/)).toBeVisible();
  await expect(confirmar).toBeDisabled();
  await modal.getByRole('button', { name: 'Elegir sugerencia' }).click();
  await expect(modal.getByText('Cliente elegido: Bodega E2E Uno')).toBeVisible();
  await modal.getByRole('searchbox', { name: 'Buscar cliente' }).fill('Bodega E2E Dos');
  await modal.getByRole('button', { name: 'Buscar', exact: true }).click();
  await expect(modal.getByRole('button', { name: 'Bodega E2E Uno', exact: true })).toHaveCount(0);
  await modal.getByRole('button', { name: 'Bodega E2E Dos', exact: true }).click();
  const primerPost = page.waitForResponse(r => r.url().endsWith('/api/ventas-libres') && r.request().method() === 'POST');
  await confirmar.click();
  const primera = await primerPost;
  expect(primera.status(), await primera.text()).toBe(201);
  const venta = await primera.json();
  expect(venta).toMatchObject({ clienteId: seed.users.clients[1].clienteId, referenciaComprador: 'Bodega E2E Dos' });
  const repetida = await request.post(apiOrigin + '/ventas-libres', { headers, data: primera.request().postDataJSON() });
  expect(repetida.status()).toBe(201);
  expect((await repetida.json()).id).toBe(venta.id);
  expect(await stock()).toBe(antes - 1);

  expect((await request.delete(apiOrigin + '/clientes/' + seed.users.clients[1].clienteId, {
    headers: { authorization: 'Bearer ' + admin },
  })).status()).toBe(204);
  const prohibida = await request.post(apiOrigin + '/ventas-libres', {
    headers, data: { ...primera.request().postDataJSON(), operacionId: 'prohibida-mobile-2026' },
  });
  expect(prohibida.status(), await prohibida.text()).toBe(403);
  expect(await stock()).toBe(antes - 1);

  const denegado = await browser.newContext({ baseURL: process.env.OLITRACK_WEB_ORIGIN ?? "http://127.0.0.1:4200", viewport: { width: 320, height: 640 }, permissions: [] });
  await denegado.addInitScript(() => {
    navigator.geolocation.getCurrentPosition = (_ok, error) => error?.({ code: 1, message: 'denied' } as GeolocationPositionError);
    const consulta = navigator.permissions.query.bind(navigator.permissions);
    navigator.permissions.query = descriptor => descriptor.name === 'geolocation'
      ? Promise.resolve({ state: 'denied' } as PermissionStatus) : consulta(descriptor);
  });
  const sinGps = await denegado.newPage();
  await login(sinGps, conductor.email);
  await sinGps.getByRole('button', { name: '+ Nueva venta libre' }).click();
  const ventaSinGps = sinGps.getByRole('dialog').filter({ hasText: 'Nueva venta' });
  await ventaSinGps.getByLabel('Vender a').selectOption('registrado');
  await expect(ventaSinGps.getByText('No hay una sugerencia por GPS. Puedes buscar por nombre.')).toBeVisible();
  await expect(ventaSinGps.getByRole('button', { name: 'Bodega E2E Uno', exact: true })).toBeVisible();
  await ventaSinGps.getByLabel('Vender a').selectOption('sinCliente');
  await ventaSinGps.getByRole('combobox', { name: 'Producto', exact: true }).selectOption(seed.product.id);
  const segundaRespuesta = sinGps.waitForResponse(r => r.url().endsWith('/api/ventas-libres') && r.request().method() === 'POST');
  await ventaSinGps.getByRole('button', { name: 'Confirmar venta' }).click();
  const segunda = await segundaRespuesta;
  expect(segunda.status(), await segunda.text()).toBe(201);
  expect((await segunda.json()).clienteId ?? null).toBeNull();
  expect(await stock()).toBe(antes - 2);
  expect(await apiGet(request, '/ventas-libres/mis-ventas', token)).toHaveLength(2);
  const movimientos = await apiGet(request, '/inventario/producto/' + seed.product.id + '/kardex', admin);
  expect(movimientos.filter((m: any) => m.tipoMovimiento === 'VENTA_LIBRE')).toHaveLength(2);
  await denegado.close();
});


test('móvil: centrar GPS reciente, renovar GPS antiguo y conservar ruta y vista ante rechazo', async ({ page, browser, request }) => {
  test.setTimeout(90_000);
  await page.setViewportSize({ width: 320, height: 640 });
  const client = await signIn(request, seed.users.clients[0].email);
  const pedido = await request.post(apiOrigin + '/pedidos', {
    headers: { authorization: 'Bearer ' + client },
    data: {
      direccionEntrega: 'Destino ficticio GPS',
      ubicacionEntrega: { latitud: -13.164, longitud: -74.218 },
      metodoPago: 'EFECTIVO',
      productos: [{ productoId: seed.product.id, cantidad: 2 }],
    },
  });
  expect(pedido.ok(), await pedido.text()).toBeTruthy();
  const orden = await pedido.json();
  const driver = seed.users.drivers.find(usuario => usuario.repartidorId === orden.repartidorId)!;
  expect(driver).toBeTruthy();
  const medirCentro = async (vista: Page) => {
    const mapa = vista.locator('.leaflet-container');
    const marcador = mapa.locator('.leaflet-marker-icon').filter({ has: vista.getByText('R', { exact: true }) });
    const [marco, gps] = await Promise.all([mapa.boundingBox(), marcador.boundingBox()]);
    if (!marco || !gps) return Infinity;
    return Math.hypot(marco.x + marco.width / 2 - (gps.x + gps.width / 2), marco.y + marco.height / 2 - (gps.y + gps.height));
  };
  const desplazar = async (vista: Page) => {
    const mapa = vista.locator('.leaflet-container');
    await mapa.scrollIntoViewIfNeeded();
    const medida = (await mapa.boundingBox())!;
    const x = medida.x + medida.width / 2, y = medida.y + medida.height / 2;
    await vista.mouse.move(x, y);
    await vista.mouse.down();
    await vista.mouse.move(x + 85, y - 30, { steps: 8 });
    await vista.mouse.up();
  };
  const linea = (vista: Page) => vista.locator('.leaflet-overlay-pane path').first();
  const actualizacion = page.waitForResponse(r => r.url().endsWith('/ubicacion') && r.request().method() === 'PUT');
  await login(page, driver.email);
  await actualizacion;
  await expect(linea(page)).toBeVisible();
  await desplazar(page);
  await expect.poll(() => medirCentro(page)).toBeGreaterThan(35);
  await page.getByRole('button', { name: 'Centrar mi posición' }).click();
  await expect.poll(() => medirCentro(page)).toBeLessThan(5);
  await expect(linea(page)).toBeVisible();

  const vieja = await request.patch(
    'http://127.0.0.1:8080/v1/projects/demo-olitrack-integration/databases/(default)/documents/repartidores/'
      + driver.repartidorId + '?updateMask.fieldPaths=ubicacionActual.actualizadoEn',
    { headers: { authorization: 'Bearer owner' }, data: {
      fields: { ubicacionActual: { mapValue: { fields: {
        actualizadoEn: { timestampValue: new Date(Date.now() - 60 * 60_000).toISOString() },
      } } } },
    } },
  );
  expect(vieja.ok(), await vieja.text()).toBeTruthy();
  const contexto = await browser.newContext({
    baseURL: process.env.OLITRACK_WEB_ORIGIN ?? 'http://127.0.0.1:4200', viewport: { width: 390, height: 844 },
  });
  await contexto.addInitScript(() => {
    Object.assign(window, { gpsPruebaDisponible: false });
    navigator.geolocation.getCurrentPosition = (ok, error) => {
      if (Reflect.get(window, 'gpsPruebaDisponible')) {
        ok({ coords: { latitude: -13.1591, longitude: -74.2241 }, timestamp: Date.now() } as GeolocationPosition);
      } else {
        error?.({ code: 1, message: 'Permiso denegado' } as GeolocationPositionError);
      }
    };
  });
  const renovado = await contexto.newPage();
  await login(renovado, driver.email);
  await renovado.getByRole('button', { name: 'Centrar mi posición' }).click();
  await expect(renovado.getByText('No se pudo obtener tu ubicación. Revisa el permiso de GPS.')).toBeVisible();
  await desplazar(renovado);
  const centroAntes = await medirCentro(renovado);
  await renovado.getByRole('button', { name: 'Centrar mi posición' }).click();
  await expect(renovado.getByText('No se pudo obtener tu ubicación. Revisa el permiso de GPS.')).toBeVisible();
  expect(await medirCentro(renovado)).toBeCloseTo(centroAntes, 0);
  await renovado.evaluate(() => Reflect.set(window, 'gpsPruebaDisponible', true));
  const put = renovado.waitForResponse(r => r.url().endsWith('/ubicacion') && r.request().method() === 'PUT');
  await renovado.getByRole('button', { name: 'Centrar mi posición' }).click();
  expect((await put).ok()).toBeTruthy();
  await expect.poll(() => medirCentro(renovado)).toBeLessThan(5);
  await expect(linea(renovado)).toBeVisible();
  await contexto.close();
});
