// POST /api/notify
// アプリが会議室に入ったことを検知したとき、本人の Teams に「参加 URL つきの会議カード」を届ける。
// body: { kind: "meeting", room, subject, start, end, invited, joinUrl, materialUrl }（start/end はミリ秒）
import { app } from '@azure/functions';
import { verifyRequest } from '../lib/auth.js';
import { isTeamsConfigured, meetingCard, postCard } from '../lib/teams.js';
import { errorResponse } from '../lib/http.js';

const str = (v, max = 300) => (typeof v === 'string' ? v.slice(0, max) : '');

app.http('notify', {
  methods: ['POST'],
  authLevel: 'anonymous',
  handler: async (request, context) => {
    try {
      const user = await verifyRequest(request);
      if (!isTeamsConfigured()) {
        return { status: 200, jsonBody: { sent: false, reason: 'TEAMS_WEBHOOK_URL が未設定です' } };
      }
      let body;
      try {
        body = await request.json();
      } catch {
        return { status: 400, jsonBody: { error: 'JSON で送ってください' } };
      }
      if (body?.kind !== 'meeting' || !str(body.room) || !str(body.subject)) {
        return { status: 400, jsonBody: { error: 'kind=meeting と room・subject が必要です' } };
      }
      const card = meetingCard({
        room: str(body.room, 100),
        subject: str(body.subject, 200),
        start: Number(body.start) || Date.now(),
        end: Number(body.end) || Date.now(),
        invited: Number(body.invited) || 0,
        joinUrl: str(body.joinUrl, 2000),
        materialUrl: str(body.materialUrl, 2000),
      });
      await postCard(card, { recipient: user.upn, kind: 'meeting' });
      context.log(`meeting card sent to ${user.upn}`);
      return { status: 200, jsonBody: { sent: true } };
    } catch (e) {
      if (String(e.message).startsWith('Teams webhook')) {
        context.error(e);
        return { status: 502, jsonBody: { error: 'Teams への送信に失敗しました' } };
      }
      return errorResponse(e, context);
    }
  },
});
