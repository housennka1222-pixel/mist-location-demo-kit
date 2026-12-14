// Microsoft Entra ID のアクセストークンを確かめる。
// アプリは「api://<クライアントID>/access_as_user」のトークンを Authorization: Bearer で送ってくる。
import { createRemoteJWKSet, jwtVerify } from 'jose';

const REQUIRED_SCOPE = 'access_as_user';
let jwks;

function settings() {
  const tenantId = process.env.TENANT_ID;
  const clientId = process.env.API_CLIENT_ID;
  if (!tenantId || !clientId) throw new Error('TENANT_ID / API_CLIENT_ID が設定されていません');
  return { tenantId, clientId };
}

export class AuthError extends Error {
  constructor(message, status = 401) {
    super(message);
    this.status = status;
  }
}

/** 正しいトークンならユーザー情報を返す。だめなら AuthError を投げる。 */
export async function verifyRequest(request) {
  const header = request.headers.get('authorization') || '';
  const m = header.match(/^Bearer\s+(.+)$/i);
  if (!m) throw new AuthError('サインインが必要です');

  const { tenantId, clientId } = settings();
  jwks ??= createRemoteJWKSet(
    new URL(process.env.JWKS_URL || `https://login.microsoftonline.com/${tenantId}/discovery/v2.0/keys`),
  );

  let payload;
  try {
    ({ payload } = await jwtVerify(m[1], jwks, {
      // v1 / v2 どちらの形式のトークンでも受け付ける
      issuer: [`https://login.microsoftonline.com/${tenantId}/v2.0`, `https://sts.windows.net/${tenantId}/`],
      audience: [clientId, `api://${clientId}`],
      clockTolerance: 60,
    }));
  } catch (e) {
    throw new AuthError(`トークンが正しくありません（${e.code || e.message}）`);
  }

  if (payload.tid !== tenantId) throw new AuthError('この組織のアカウントではありません', 403);
  const scopes = String(payload.scp || '').split(' ');
  if (!scopes.includes(REQUIRED_SCOPE)) throw new AuthError('必要な権限（access_as_user）がありません', 403);

  return {
    oid: payload.oid,
    name: payload.name || payload.preferred_username || '',
    upn: payload.preferred_username || payload.upn || '',
  };
}
