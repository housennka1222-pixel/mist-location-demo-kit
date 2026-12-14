# 位置情報デモ（Mist SDK / Android + Microsoft 365）

Juniper Mist の BLE 屋内測位と Microsoft 365（Entra ID・Graph・Teams）を組み合わせた、オフィス向け位置情報アプリのサンプルです。
Android アプリと、Mist API への中継サーバー（Azure Functions）で構成されています。

*A sample Android app and Azure Functions backend that combine Juniper Mist BLE indoor location with Microsoft 365 (Entra ID, Graph, Teams). Bring your own Mist org and Entra ID tenant.*

## できること

| 機能 | アプリでの動き |
|---|---|
| 現在地の表示 | メイン画面。マップ上の青い点・名前・軌跡、上に「現在地：○○」 |
| 入退室の記録 | 入った部屋が緑に光り、通知「「会議室A」に入りました」、入退室の履歴（`10:02:15　入室　会議室A`） |
| 会議の案内 | 会議室を場所にした予定があれば、［会議に参加］［資料を開く］つきの案内を Teams のチャットに送る（サーバー経由）。画面にも同じカード |
| Teams のステータス | 部屋に入るとステータスメッセージを「会議室A にいます」に更新（Graph / Presence.ReadWrite） |
| 出社率・会議室の使用率 | 利用状況画面。部署別の出社率、会議室の使用率、予約あり・未入室（空予約）、まもなく空く会議室（開始 15 分で解放） |
| 会議室ごとの出席者 | 会議室をタップ → 出席率、招待者ごとの在室／未着、［未着の人に Teams で連絡］、入退室の記録 |
| 備品の場所・持ち出し通知 | 備品画面（Asset Visibility）。検索、マップ上の場所、移動履歴。持ち出しと毎朝の棚卸しはサーバーのタイマーが Teams に通知 |

- エリア（vBeacon）に近づくと、Mist ポータルで登録したメッセージと URL を通知

## 自分の環境で使う（はじめに）

このリポジトリには、作者の環境の ID・URL・トークンは入っていない。自分の値を次の場所に入れて使う。

必要なもの：vBLE 対応の Mist AP とフロアマップを設定済みの Mist Org、Microsoft Entra ID テナント（Microsoft 365）、Azure サブスクリプション（Functions）、Android 8.0 以上の BLE 対応スマートフォン。


1. **Mist**：Org ID、Mobile SDK シークレット、閲覧専用 API トークンを用意する
2. **Entra ID**：アプリを登録し、`api://<クライアントID>/access_as_user` スコープを公開する。Android プラットフォームにパッケージ名 `jp.demo.mistlocation` と署名ハッシュを登録する。Graph の委任権限 `Calendars.Read` / `Place.Read.All` / `Presence.ReadWrite` を付ける
3. **中継サーバー（Azure Functions）**：`server/local.settings.sample.json` を `server/local.settings.json` にコピーして値を入れる（手元で動かす場合）。Azure 上では同じ名前の値を関数アプリの環境変数に入れる
4. **アプリ**：`config.sample.properties` を `config.properties` にコピーして、クライアント ID・テナント ID・署名ハッシュ・サーバー URL を入れる
5. **GitHub Actions を使う場合**：Settings > Secrets and variables > Actions に次を入れる

| 種類 | 名前 | 内容 |
|---|---|---|
| Variables | `MS_CLIENT_ID` / `MS_TENANT_ID` / `MS_SIGNATURE_HASH` / `API_BASE_URL` | アプリに組み込む値（config.properties と同じ） |
| Variables | `AZURE_FUNCTIONAPP_NAME` | デプロイ先の関数アプリ名。未設定ならテストだけ |
| Variables | `FIREBASE_APP_ID` | 任意。Firebase App Distribution で配信する場合 |
| Secrets | `AZURE_CLIENT_ID` / `AZURE_TENANT_ID` / `AZURE_SUBSCRIPTION_ID` | Azure へのデプロイ（OIDC） |
| Secrets | `ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` | 配布用の署名鍵（`create_release_key.bat` で作る） |
| Secrets | `FIREBASE_SERVICE_ACCOUNT` | 任意。Firebase で配信する場合 |

`config.properties`・`local.properties`・`server/local.settings.json`・`*.jks` は `.gitignore` 済みなので、Git には入らない。

## 構成

```
app/        Android アプリ（Kotlin）
server/     中継サーバー（Azure Functions / Node.js）
.github/    自動ビルド・配信・デプロイ（GitHub Actions）
config.sample.properties   アプリに組み込む設定のひな形（config.properties にコピーして使う）
```

```
スマホアプリ ──サインイン──▶ Microsoft Entra ID（トークン発行）
     │
     ├─ トークンを付けて ──▶ 中継サーバー ──API トークン──▶ Mist API
     │                      （テナントを確認して、SDK の接続情報・利用状況を返す）
     ├─ 測位（Mist SDK）──▶ Mist Cloud
     └─ 予定・会議室 ──────▶ Microsoft Graph
```

## 追加のサーバー設定（任意）

| 設定 | 内容 |
|---|---|
| `DEPARTMENTS` | 部署ごとの出社率。`営業:5,技術:6,総務:2`（部署名:人数）。部署は Mist の表示名の先頭の語（「営業 山田」なら営業）で判定 |
| `TEAMS_WEBHOOK_URL` | Teams のワークフロー（Power Automate）「Teams Webhook 要求を受信したとき」の URL。届いた `attachments[0].content`（Adaptive Card）を「チャットまたはチャネルにカードを投稿する」で投稿する。送り先は本文の `recipient`（UPN）を使う |
| `ASSET_WATCH_SITE_ID` / `ASSET_WATCH_MAP_ID` / `ASSET_WATCH_FLOOR_NAME` | 備品の持ち出しを見張るフロア |
| `ASSET_NOTIFY_TO` | 持ち出し・棚卸しの通知先（UPN） |

Microsoft Graph の権限：`Presence.ReadWrite`（Teams のステータス更新）を Entra のアプリに追加する。会議室の予約（空予約の検知）は既存の `Calendars.Read` と `Place.Read.All` で取れる。

## 秘密の値

| 値 | 置き場所 |
|---|---|
| Mist SDK トークン / Org ID / 閲覧専用 API トークン | Azure Functions の環境変数（アプリには入れない） |
| 署名鍵（release.jks）とパスワード | 作成した PC（%USERPROFILE%\.mist-demo）と GitHub Secrets |
| Entra のクライアント ID・テナント ID・署名ハッシュ・サーバー URL | config.properties か GitHub Variables（秘密ではないが、自分の環境の値なので Git には入れない） |

## セキュリティの考え方

- **Mist の API トークンはサーバーにだけ置く**。アプリには入れず、端末にも保存しない
- **中継サーバーは Entra ID のトークンを検証する**（署名・発行元テナント・宛先・スコープ `access_as_user`）。自分のテナント以外のアカウントからの呼び出しは拒否する
- **Mist の Mobile SDK シークレットは、サインインした社員のアプリに渡る**。測位に必要なため。SDK シークレットで Mist の設定や API は操作できないが、テナント内の誰でも取得できる前提で扱う
- `MIST_SITE_IDS` を設定すると、アプリから問い合わせできるサイトを限定できる
- 会議の本文や vBeacon から受け取った URL は、http / https のものだけを開く
- 制限：備品の持ち出し検知は、前回の状態を関数のメモリに持つ。関数が再起動した直後の 1 回は検知しない。また複数インスタンスに広がると重複して通知することがある（デモ向けの割り切り）

## 中継サーバーの API

| パス | 内容 |
|---|---|
| `GET /api/config` | Mist SDK の接続情報（orgId, sdkToken）、表示名、社員数 |
| `GET /api/usage?siteId=&mapId=` | 在席者（入っているゾーン ID・入室時刻・部署つき）、ゾーンごとの人数、部署ごとの出社数 |
| `GET /api/floor?siteId=&mapId=` | ゾーンの形と、BLE タグを付けた備品の位置・部屋（メートル） |
| `POST /api/notify` | 会議室に入ったときの会議の案内を、本人の Teams に送る |

タイマー（Teams 通知が設定されているときだけ動く）

| 名前 | 内容 |
|---|---|
| `assetWatch` | 5 分ごと。見張るフロアの外に出た備品を「持ち出しを検知」として Teams に送る |
| `assetInventory` | 毎朝 9:00（日本時間）。フロアで見えている備品の台数を「朝の棚卸し」として Teams に送る |

どちらも `Authorization: Bearer <api://クライアントID/access_as_user のトークン>` が必要。
サーバーは署名・発行元テナント・宛先・スコープを確認する。

テスト：`cd server && npm ci && npm test`

## 自動ビルド（GitHub Actions）

- `Android build & distribute`：main への push か手動実行で、署名つき APK を作る。Artifacts からダウンロードできる。Firebase の設定があればテスターに配信
- `Server test & deploy`：server/ を変えて push すると、テストしてから Azure にデプロイ

## 手元の PC でビルドする場合（開発用）

- `create_release_key.bat`：配布用の署名鍵を作る（1 回だけ）
- `show_signature_hash.bat`：この PC のデバッグ鍵の署名ハッシュを表示
- `build_install.bat`：USB でつないだスマホにビルドしてインストール
- 手元で設定を上書きしたいときは `local.properties` に `api.baseUrl=...` などを書く（Git には入らない）

## ライセンス

[LICENSE](LICENSE) を参照。
