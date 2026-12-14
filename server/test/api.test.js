// 中継 API のテスト：偽の Entra 鍵サーバーと偽の Mist API を立てて、関数の中身を確かめる
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { generateKeyPair, exportJWK, SignJWT } from 'jose';

const TENANT = '11111111-1111-1111-1111-111111111111';
const CLIENT = '22222222-2222-2222-2222-222222222222';
const SITE = '33333333-3333-3333-3333-333333333333';
const MAP = '44444444-4444-4444-4444-444444444444';
const ZONE_A = '55555555-5555-5555-5555-555555555555';

let keys, server, verifyRequest, getUsage, isAllowedSite, getFloor, assetWatch, teams;
let assetNow = null; // 備品の見え方をテストごとに変える
const webhookBodies = [];
const now = () => Math.floor(Date.now() / 1000);

before(async () => {
  keys = await generateKeyPair('RS256');
  const jwk = { ...(await exportJWK(keys.publicKey)), kid: 'k1', alg: 'RS256', use: 'sig' };
  server = http.createServer((req, res) => {
    const send = (o) => { res.setHeader('content-type', 'application/json'); res.end(JSON.stringify(o)); };
    if (req.url === '/keys') return send({ keys: [jwk] });
    if (req.url === '/webhook') {
      let b = '';
      req.on('data', (c) => (b += c));
      req.on('end', () => { webhookBodies.push(JSON.parse(b)); res.statusCode = 202; res.end(); });
      return;
    }
    if (req.headers.authorization !== 'Token mist-secret') { res.statusCode = 401; return send({}); }
    if (req.url.endsWith(`/stats/maps/${MAP}/sdkclients`)) {
      return send([
        { id: 'c1', name: '営業 山田', last_seen: now() - 30 },
        { id: 'c2', name: '昔の人', last_seen: now() - 3600 },
      ]);
    }
    if (req.url.includes('/stats/zones')) return send([{ id: ZONE_A, name: 'Conference_Room_A', num_sdkclients: 1 }]);
    if (req.url.endsWith('/stats/sdkclients/c1')) return send({ id: 'c1', zones: [{ id: ZONE_A, since: now() - 60 }] });
    if (req.url.endsWith(`/sites/${SITE}/maps/${MAP}`)) return send({ id: MAP, name: '3F', ppm: 10 });
    if (req.url.endsWith(`/sites/${SITE}/zones`)) {
      return send([
        { id: ZONE_A, name: '会議室A', map_id: MAP, vertices: [{ x: 0, y: 0 }, { x: 100, y: 0 }, { x: 100, y: 100 }, { x: 0, y: 100 }] },
        { id: 'z-other', name: '別フロア', map_id: 'other', vertices: [{ x: 0, y: 0 }, { x: 1, y: 0 }, { x: 1, y: 1 }] },
      ]);
    }
    if (req.url.endsWith(`/sites/${SITE}/stats/assets`)) {
      const t = assetNow ?? now();
      return send([
        { mac: 'aa01', name: '移動式ディスプレイ #1', map_id: MAP, x: 50, y: 50, last_seen: t - 30 },
        { mac: 'aa02', name: '会議用カメラ', map_id: MAP, x: 500, y: 50, last_seen: t - 30 },
        { mac: 'aa03', name: '貸出PC', map_id: 'other', x: 1, y: 1, last_seen: t - 30 },
      ]);
    }
    res.statusCode = 404; send({});
  });
  await new Promise((r) => server.listen(0, r));
  const base = `http://127.0.0.1:${server.address().port}`;
  Object.assign(process.env, {
    TENANT_ID: TENANT, API_CLIENT_ID: CLIENT, JWKS_URL: `${base}/keys`,
    MIST_API_BASE: base, MIST_API_TOKEN: 'mist-secret', MIST_SITE_IDS: SITE,
    DEPARTMENTS: '営業:5, 技術:6, 総務:2', TEAMS_WEBHOOK_URL: `${base}/webhook`,
    ASSET_WATCH_SITE_ID: SITE, ASSET_WATCH_MAP_ID: MAP, ASSET_WATCH_FLOOR_NAME: '3F フロア',
  });
  ({ verifyRequest } = await import('../src/lib/auth.js'));
  ({ getUsage, isAllowedSite, getFloor } = await import('../src/lib/mist.js'));
  assetWatch = await import('../src/lib/assetWatch.js');
  teams = await import('../src/lib/teams.js');
});
after(() => server.close());

async function token(overrides = {}) {
  const claims = { tid: TENANT, scp: 'access_as_user', name: '山田 太郎', preferred_username: 'yamada@example.com', oid: 'o1', ...overrides };
  return new SignJWT(claims).setProtectedHeader({ alg: 'RS256', kid: 'k1' })
    .setIssuer(overrides.iss || `https://login.microsoftonline.com/${TENANT}/v2.0`)
    .setAudience(overrides.aud || CLIENT).setIssuedAt().setExpirationTime('1h').sign(keys.privateKey);
}
const req = (t) => ({ headers: new Headers(t ? { authorization: `Bearer ${t}` } : {}) });

test('正しいトークンは通る（v2 / v1 形式とも）', async () => {
  assert.equal((await verifyRequest(req(await token()))).name, '山田 太郎');
  const v1 = await token({ iss: `https://sts.windows.net/${TENANT}/`, aud: `api://${CLIENT}` });
  assert.equal((await verifyRequest(req(v1))).upn, 'yamada@example.com');
});

test('トークンなし・他テナント・権限なし・別アプリ宛ては拒否', async () => {
  await assert.rejects(verifyRequest(req()), { status: 401 });
  await assert.rejects(verifyRequest(req(await token({ tid: '99999999-9999-9999-9999-999999999999' }))), { status: 403 });
  await assert.rejects(verifyRequest(req(await token({ scp: 'User.Read' }))), { status: 403 });
  await assert.rejects(verifyRequest(req(await token({ aud: 'someone-else' }))), { status: 401 });
  const other = await generateKeyPair('RS256');
  const forged = await new SignJWT({ tid: TENANT, scp: 'access_as_user' }).setProtectedHeader({ alg: 'RS256', kid: 'k1' })
    .setIssuer(`https://login.microsoftonline.com/${TENANT}/v2.0`).setAudience(CLIENT).setExpirationTime('1h').sign(other.privateKey);
  await assert.rejects(verifyRequest(req(forged)), { status: 401 });
});

test('利用状況：直近10分の人だけ、入っているゾーンつきで返す', async () => {
  const u = await getUsage(SITE, MAP);
  assert.deepEqual(u.people.map((p) => [p.name, p.zoneIds, p.department]), [['営業 山田', [ZONE_A], '営業']]);
  assert.ok(u.people[0].zoneSince[ZONE_A] > 0);
  assert.deepEqual(u.departments, [
    { name: '営業', total: 5, present: 1 },
    { name: '技術', total: 6, present: 0 },
    { name: '総務', total: 2, present: 0 },
  ]);
  assert.deepEqual(u.zones, [{ id: ZONE_A, name: 'Conference_Room_A', people: 1 }]);
});

test('許可されていないサイトは弾く', () => {
  assert.equal(isAllowedSite(SITE), true);
  assert.equal(isAllowedSite('66666666-6666-6666-6666-666666666666'), false);
});

test('フロア：ゾーンの形と備品の位置をメートルで返し、備品の入っているゾーンを判定する', async () => {
  const f = await getFloor(SITE, MAP);
  assert.deepEqual(f.zones.map((z) => [z.name, z.polygon[2]]), [['会議室A', [10, 10]]]);
  const byName = Object.fromEntries(f.assets.map((a) => [a.name, a]));
  assert.equal(byName['移動式ディスプレイ #1'].zone, '会議室A');
  assert.equal(byName['移動式ディスプレイ #1'].x, 5);
  assert.equal(byName['会議用カメラ'].zone, '');
  assert.equal(byName['貸出PC'].onMap, false);
});

test('会議カード：参加・資料ボタンつき、https 以外の URL はボタンにしない', () => {
  const c = teams.meetingCard({
    room: '会議室A', subject: '営業定例', start: Date.UTC(2026, 0, 1, 1, 0), end: Date.UTC(2026, 0, 1, 2, 0),
    invited: 4, joinUrl: 'https://teams.microsoft.com/l/meetup-join/x', materialUrl: 'javascript:alert(1)',
  });
  assert.equal(c.body[0].text, '「会議室A」に入室しました');
  assert.match(c.body[2].items[1].text, /10:00–11:00 ・ 会議室A ・ 招待 4人/);
  assert.deepEqual(c.actions.map((a) => a.title), ['会議に参加']);
});

test('備品の見守り：フロアの外に出たら持ち出しとして Teams に送る（初回は状態を覚えるだけ）', async () => {
  assetWatch._resetForTest();
  webhookBodies.length = 0;
  assetNow = now();
  assert.deepEqual(await assetWatch.checkAssets({ now: assetNow }), []);
  // 20 分間どの備品も見えていない → 前回フロアにいた 2 台を持ち出しとして通知（別フロアの貸出PCは対象外）
  const sent = [];
  const left = await assetWatch.checkAssets({ now: assetNow + 20 * 60, send: async (card, o) => sent.push([card, o]) });
  assert.deepEqual(left.map((a) => [a.asset, a.lastZone]).sort(), [['会議用カメラ', ''], ['移動式ディスプレイ #1', '会議室A']]);
  assert.match(sent[0][0].body[1].text, /3F フロア の外に移動しました/);
  assetNow = null;
});

test('朝の棚卸し：見えている台数と所在不明を Webhook に送る', async () => {
  webhookBodies.length = 0;
  const r = await assetWatch.morningInventory();
  assert.deepEqual(r, { found: 2, total: 3, missing: ['貸出PC'] });
  assert.equal(webhookBodies.length, 1);
  assert.equal(webhookBodies[0].kind, 'inventory');
  assert.equal(webhookBodies[0].attachments[0].content.body[0].text, '朝の棚卸し：2 / 3 台の場所を確認');
});

test('すべての関数モジュールが読み込める（import の切れ・構文エラーの検出）', async () => {
  for (const f of ['assetWatch', 'config', 'floor', 'notify', 'usage']) {
    await import(`../src/functions/${f}.js`);
  }
});
