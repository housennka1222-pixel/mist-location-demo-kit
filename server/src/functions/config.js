// GET /api/config
// サインイン済みの社員に、Mist SDK の接続情報を渡す。
import { app } from '@azure/functions';
import { verifyRequest } from '../lib/auth.js';
import { errorResponse } from '../lib/http.js';

app.http('config', {
  methods: ['GET'],
  authLevel: 'anonymous', // 認証は Entra のトークンで行う
  handler: async (request, context) => {
    try {
      const user = await verifyRequest(request);
      context.log(`config requested by ${user.upn}`);
      return {
        status: 200,
        headers: { 'Cache-Control': 'no-store' },
        jsonBody: {
          orgId: process.env.MIST_ORG_ID || '',
          sdkToken: process.env.MIST_SDK_TOKEN || '',
          displayName: user.name,
          employeeCount: Number(process.env.EMPLOYEE_COUNT || 0),
        },
      };
    } catch (e) {
      return errorResponse(e, context);
    }
  },
});
