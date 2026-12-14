// Teams への通知。Teams の「ワークフロー」（Power Automate）の Webhook に Adaptive Card を送る。
// 送り先 URL は秘密なのでサーバーの設定 TEAMS_WEBHOOK_URL にだけ置く。
// 受け取ったワークフロー側では recipient（UPN）を使って、本人とのチャットに Flow ボットとして投稿する想定。

export const isTeamsConfigured = () => Boolean(process.env.TEAMS_WEBHOOK_URL);

/** Adaptive Card を 1 枚送る。設定がなければ送らずに false を返す */
export async function postCard(card, { recipient = '', kind = '' } = {}) {
  const url = process.env.TEAMS_WEBHOOK_URL;
  if (!url) return false;
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      type: 'message',
      recipient,
      kind,
      attachments: [{ contentType: 'application/vnd.microsoft.card.adaptive', contentUrl: null, content: card }],
    }),
    signal: AbortSignal.timeout(10_000),
  });
  if (!res.ok) {
    const err = new Error(`Teams webhook ${res.status}`);
    err.status = res.status;
    throw err;
  }
  return true;
}

const hhmm = (ms) =>
  new Date(ms).toLocaleTimeString('ja-JP', { timeZone: 'Asia/Tokyo', hour: '2-digit', minute: '2-digit' });

function card(body, actions = []) {
  return {
    $schema: 'http://adaptivecards.io/schemas/adaptive-card.json',
    type: 'AdaptiveCard',
    version: '1.4',
    body,
    actions,
  };
}

const isHttp = (u) => typeof u === 'string' && /^https:\/\//i.test(u);

/** 会議室に入ったとき：「会議室A」に入室しました／この部屋で会議が予定されています＋参加・資料ボタン */
export function meetingCard({ room, subject, start, end, invited, joinUrl, materialUrl }) {
  const actions = [];
  if (isHttp(joinUrl)) actions.push({ type: 'Action.OpenUrl', title: '会議に参加', url: joinUrl });
  if (isHttp(materialUrl)) actions.push({ type: 'Action.OpenUrl', title: '資料を開く', url: materialUrl });
  return card(
    [
      { type: 'TextBlock', text: `「${room}」に入室しました`, weight: 'Bolder', wrap: true },
      { type: 'TextBlock', text: 'この部屋で会議が予定されています', wrap: true, spacing: 'None' },
      {
        type: 'Container',
        style: 'emphasis',
        items: [
          { type: 'TextBlock', text: subject, weight: 'Bolder', size: 'Medium', wrap: true },
          {
            type: 'TextBlock',
            text: `${hhmm(start)}–${hhmm(end)} ・ ${room}${invited ? ` ・ 招待 ${invited}人` : ''}`,
            isSubtle: true,
            spacing: 'None',
            wrap: true,
          },
        ],
      },
      { type: 'TextBlock', text: '会議室を場所にした予定と自動で照合', isSubtle: true, size: 'Small', wrap: true },
    ],
    actions,
  );
}

/** 備品の持ち出し：○○ が 3F フロアの外に移動しました／最後の場所 */
export function assetLeftCard({ asset, floor, lastZone, at }) {
  return card([
    { type: 'TextBlock', text: '持ち出しを検知', weight: 'Bolder', color: 'Attention' },
    { type: 'TextBlock', text: `${asset} が\n${floor} の外に移動しました`, wrap: true },
    {
      type: 'TextBlock',
      text: `最後の場所：${lastZone || '不明'} ・ ${hhmm(at)}`,
      isSubtle: true,
      wrap: true,
    },
  ]);
}

/** 朝の棚卸し：24 / 24 台の場所を確認 */
export function inventoryCard({ found, total, missing }) {
  return card([
    { type: 'TextBlock', text: `朝の棚卸し：${found} / ${total} 台の場所を確認`, weight: 'Bolder', wrap: true },
    {
      type: 'TextBlock',
      text: missing.length ? `所在不明：${missing.join('、')}` : '所在不明の備品はありません',
      wrap: true,
      color: missing.length ? 'Attention' : 'Default',
    },
  ]);
}
