// GET /api/config
// サインイン済みの社員に、Mist SDK の接続情報を渡す。
import { app } from '@azure/functions';
import { verifyRequest, AuthError } from '../lib/auth.js';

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

export function errorResponse(e, context) {
  if (e instanceof AuthError) return { status: e.status, jsonBody: { error: e.message } };
  context.error(e);
  return { status: 500, jsonBody: { error: 'サーバーでエラーが発生しました' } };
}

/** Mist API 由来のエラーを、アプリに分かる形にする。該当しなければ null */
export function mistErrorResponse(e, context) {
  if ((e.status === 401 || e.status === 403) && e.message?.startsWith('Mist API')) {
    context.error(e);
    return { status: 502, jsonBody: { error: 'サーバーの Mist API トークンが無効か、権限がありません' } };
  }
  if (e.status === 429) return { status: 503, jsonBody: { error: 'Mist API の呼び出し上限に達しました。少し待ってください' } };
  return null;
}
