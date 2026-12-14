// Mist API を閲覧専用トークンで呼ぶ（トークンはサーバーの設定にだけ置き、アプリには渡さない）
const ACTIVE_WINDOW_SEC = 10 * 60;
// 在席者ごとに詳細を取りに行くので、同時に投げる数を絞る（Mist API の呼び出し上限への配慮）
const DETAIL_CONCURRENCY = 5;

/** items を最大 limit 件ずつ並行で fn に通し、元の順番で結果を返す */
async function mapLimit(items, limit, fn) {
  const results = new Array(items.length);
  let next = 0;
  const worker = async () => {
    while (next < items.length) {
      const i = next++;
      results[i] = await fn(items[i]);
    }
  };
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
  return results;
}

function host() {
  return process.env.MIST_API_HOST || 'api.ac2.mist.com';
}

async function get(path) {
  const token = process.env.MIST_API_TOKEN;
  if (!token) throw new Error('MIST_API_TOKEN が設定されていません');
  const base = process.env.MIST_API_BASE || `https://${host()}`; // MIST_API_BASE はテスト用
  const res = await fetch(`${base}${path}`, {
    headers: { Authorization: `Token ${token}`, Accept: 'application/json' },
    signal: AbortSignal.timeout(10_000),
  });
  if (!res.ok) {
    const err = new Error(`Mist API ${res.status} (${path.split('?')[0]})`);
    err.status = res.status;
    throw err;
  }
  return res.json();
}

/** 許可されたサイトかどうか（MIST_SITE_IDS が空なら制限なし） */
export function isAllowedSite(siteId) {
  const allowed = (process.env.MIST_SITE_IDS || '').split(',').map((s) => s.trim()).filter(Boolean);
  return allowed.length === 0 || allowed.includes(siteId);
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
export const isUuid = (s) => typeof s === 'string' && UUID.test(s);

/**
 * フロアの利用状況をまとめて返す。
 *  people: 直近 10 分にアプリで見えた人（入っているゾーン ID つき）
 *  zones : ゾーンごとの人数
 */
export async function getUsage(siteId, mapId) {
  const now = Math.floor(Date.now() / 1000);
  const [clients, zoneStats] = await Promise.all([
    get(`/api/v1/sites/${siteId}/stats/maps/${mapId}/sdkclients`),
    get(`/api/v1/sites/${siteId}/stats/zones?map_id=${mapId}`),
  ]);

  const active = (clients || []).filter((c) => now - (c.last_seen || 0) <= ACTIVE_WINDOW_SEC);
  const people = await mapLimit(active, DETAIL_CONCURRENCY, async (c) => {
    const zoneIds = [];
    const zoneSince = {};
    try {
      const d = await get(`/api/v1/sites/${siteId}/stats/sdkclients/${encodeURIComponent(c.id)}`);
      for (const z of d.zones || []) {
        zoneIds.push(z.id);
        if (z.since) zoneSince[z.id] = z.since; // ゾーンに入った時刻（入退室の記録・在室時刻の表示に使う）
      }
    } catch {
      // 詳細が取れない人はゾーンなしとして扱う
    }
    const name = c.name || '';
    return { id: c.id, name, lastSeen: c.last_seen || 0, zoneIds, zoneSince, department: departmentOf(name) };
  });

  const zones = (zoneStats || []).map((z) => ({
    id: z.id,
    name: z.name || '',
    people: z.num_sdkclients ?? z.numsdkclients ?? 0,
  }));

  return { people, zones, departments: departmentStats(people), updatedAt: now };
}

/**
 * 部署の設定。DEPARTMENTS="営業:5,技術:6,総務:2"（部署名:人数）。
 * 人の部署は、Mist に登録された表示名の先頭の語（「営業 山田」なら営業）で判定する。
 */
export function departments() {
  return (process.env.DEPARTMENTS || '')
    .split(/[,、]/)
    .map((s) => s.trim())
    .filter(Boolean)
    .map((s) => {
      const [name, total] = s.split(/[:：]/).map((x) => x.trim());
      return { name, total: Number(total) || 0 };
    })
    .filter((d) => d.name);
}

export function departmentOf(displayName) {
  const first = String(displayName || '').trim().split(/[\s\u3000]+/)[0] || '';
  return departments().find((d) => d.name === first)?.name || '';
}

function departmentStats(people) {
  return departments().map((d) => ({
    name: d.name,
    total: d.total,
    present: people.filter((p) => p.department === d.name).length,
  }));
}

/** 点が多角形の中にあるか（レイキャスト法） */
export function inPolygon(x, y, poly) {
  let inside = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const [xi, yi] = poly[i];
    const [xj, yj] = poly[j];
    if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) inside = !inside;
  }
  return inside;
}

/**
 * フロアのゾーンの形と、BLE タグを付けた備品（Asset Visibility）の位置を返す。
 * Mist API の座標はマップ画像のピクセルなので、アプリの測位（メートル）に合わせて ppm で割る。
 *  zones : [{ id, name, polygon: [[x, y], ...] }]（メートル）
 *  assets: [{ id, name, x, y, zone, lastSeen, onMap }]（このマップにいない備品も onMap=false で返す）
 */
export async function getFloor(siteId, mapId) {
  const [map, zoneList, assetStats] = await Promise.all([
    get(`/api/v1/sites/${siteId}/maps/${mapId}`),
    get(`/api/v1/sites/${siteId}/zones`),
    get(`/api/v1/sites/${siteId}/stats/assets`).catch(() => []), // Asset Visibility のライセンスがない場合は空
  ]);
  const ppm = Number(map?.ppm) || 0;
  const toM = (v) => (ppm > 0 ? Number(v) / ppm : Number(v));

  const zones = (zoneList || [])
    .filter((z) => z.map_id === mapId && Array.isArray(z.vertices) && z.vertices.length >= 3)
    .map((z) => ({ id: z.id, name: z.name || '', polygon: z.vertices.map((v) => [toM(v.x), toM(v.y)]) }));

  const assets = (assetStats || []).map((a) => {
    const onMap = a.map_id === mapId && a.x != null && a.y != null;
    const x = onMap ? toM(a.x) : null;
    const y = onMap ? toM(a.y) : null;
    const zone = onMap ? zones.find((z) => inPolygon(x, y, z.polygon))?.name || '' : '';
    return {
      id: a.mac || a.id || '',
      name: a.name || a.mac || '（名前なし）',
      x,
      y,
      zone,
      lastSeen: a.last_seen || 0,
      onMap,
    };
  });

  return { mapName: map?.name || '', zones, assets, updatedAt: Math.floor(Date.now() / 1000) };
}
