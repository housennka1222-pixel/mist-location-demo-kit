// タイマー：5 分ごとに備品の持ち出しを確認、毎朝 9:00（日本時間）に棚卸し結果を Teams に送る。
// ASSET_WATCH_SITE_ID / ASSET_WATCH_MAP_ID / TEAMS_WEBHOOK_URL が設定されているときだけ動く。
import { app } from '@azure/functions';
import { checkAssets, morningInventory } from '../lib/assetWatch.js';
import { isTeamsConfigured } from '../lib/teams.js';

app.timer('assetWatch', {
  schedule: '0 */5 * * * *',
  handler: async (_timer, context) => {
    if (!isTeamsConfigured()) return;
    try {
      const left = await checkAssets();
      if (left.length) context.log(`持ち出しを検知: ${left.map((a) => a.asset).join(', ')}`);
    } catch (e) {
      context.error(e);
    }
  },
});

app.timer('assetInventory', {
  schedule: '0 0 0 * * *', // UTC 0:00 = 日本時間 9:00
  handler: async (_timer, context) => {
    if (!isTeamsConfigured()) return;
    try {
      const r = await morningInventory();
      if (r) context.log(`棚卸し: ${r.found}/${r.total}`);
    } catch (e) {
      context.error(e);
    }
  },
});
