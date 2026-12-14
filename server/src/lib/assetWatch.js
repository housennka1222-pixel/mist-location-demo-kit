// 備品の見守り：決めたフロア（マップ）の外に出た備品を検知して Teams に通知する。毎朝の棚卸しも行う。
// 状態（前回どこにいたか）は関数のメモリに持つ。関数が再起動した直後の 1 回は、検知せずに状態だけ覚える。
import { getFloor } from './mist.js';
import { assetLeftCard, inventoryCard, postCard } from './teams.js';

const SEEN_WINDOW_SEC = 15 * 60; // これより長く見えていない備品は「フロアの外」とみなす

export function watchSettings() {
  return {
    siteId: process.env.ASSET_WATCH_SITE_ID || '',
    mapId: process.env.ASSET_WATCH_MAP_ID || '',
    floorName: process.env.ASSET_WATCH_FLOOR_NAME || 'フロア',
    recipient: process.env.ASSET_NOTIFY_TO || '',
  };
}

const lastState = new Map(); // id -> { onFloor, zone, name }

/** 一度の見回り。持ち出しを検知した備品の一覧を返す（テスト用に now を渡せる） */
export async function checkAssets({ now = Math.floor(Date.now() / 1000), send = postCard } = {}) {
  const s = watchSettings();
  if (!s.siteId || !s.mapId) return [];
  const floor = await getFloor(s.siteId, s.mapId);
  const left = [];
  for (const a of floor.assets) {
    const onFloor = a.onMap && now - a.lastSeen <= SEEN_WINDOW_SEC;
    const prev = lastState.get(a.id);
    if (prev?.onFloor && !onFloor) {
      left.push({ asset: a.name, lastZone: prev.zone });
      await send(assetLeftCard({ asset: a.name, floor: s.floorName, lastZone: prev.zone, at: now * 1000 }), {
        recipient: s.recipient,
        kind: 'asset-left',
      });
    }
    lastState.set(a.id, { onFloor, zone: onFloor ? a.zone || prev?.zone || '' : prev?.zone || '', name: a.name });
  }
  return left;
}

/** 朝の棚卸し：フロアで直近に見えている備品の数を数えて Teams に送る */
export async function morningInventory({ now = Math.floor(Date.now() / 1000), send = postCard } = {}) {
  const s = watchSettings();
  if (!s.siteId || !s.mapId) return null;
  const floor = await getFloor(s.siteId, s.mapId);
  const seen = floor.assets.filter((a) => a.onMap && now - a.lastSeen <= 60 * 60);
  const missing = floor.assets.filter((a) => !seen.includes(a)).map((a) => a.name);
  const result = { found: seen.length, total: floor.assets.length, missing };
  await send(inventoryCard(result), { recipient: s.recipient, kind: 'inventory' });
  return result;
}

export const _resetForTest = () => lastState.clear();
