// GET /api/floor?siteId=...&mapId=...
// フロアのゾーンの形と、BLE タグを付けた備品の位置（Asset Visibility）を返す。
import { app } from '@azure/functions';
import { verifyRequest } from '../lib/auth.js';
import { getFloor, isAllowedSite, isUuid } from '../lib/mist.js';
import { errorResponse, mistErrorResponse } from '../lib/http.js';

app.http('floor', {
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
      const floor = await getFloor(siteId, mapId);
      return { status: 200, headers: { 'Cache-Control': 'no-store' }, jsonBody: floor };
    } catch (e) {
      return mistErrorResponse(e, context) || errorResponse(e, context);
    }
  },
});
