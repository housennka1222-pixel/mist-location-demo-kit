// GET /api/usage?siteId=...&mapId=...
// 利用状況（在席者とゾーンごとの人数）を Mist から取ってまとめて返す。
import { app } from '@azure/functions';
import { verifyRequest } from '../lib/auth.js';
import { getUsage, isAllowedSite, isUuid } from '../lib/mist.js';
import { errorResponse, mistErrorResponse } from '../lib/http.js';

app.http('usage', {
  methods: ['GET'],
  authLevel: 'anonymous',
  handler: async (request, context) => {
    try {
      await verifyRequest(request);
      const siteId = request.query.get('siteId');
      const mapId = request.query.get('mapId');
      if (!isUuid(siteId) || !isUuid(mapId)) {
        return { status: 400, jsonBody: { error: 'siteId と mapId を指定してください' } };
      }
      if (!isAllowedSite(siteId)) {
        return { status: 403, jsonBody: { error: 'このサイトは許可されていません' } };
      }
      const usage = await getUsage(siteId, mapId);
      return { status: 200, headers: { 'Cache-Control': 'no-store' }, jsonBody: usage };
    } catch (e) {
      return mistErrorResponse(e, context) || errorResponse(e, context);
    }
  },
});
