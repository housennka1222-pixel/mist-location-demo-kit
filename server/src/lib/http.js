// HTTP 関数で共通に使う応答の組み立て。
import { AuthError } from './auth.js';

/** 認証エラーはそのまま、それ以外は中身を出さずに 500 を返す */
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
