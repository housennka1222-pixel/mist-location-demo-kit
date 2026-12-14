import java.io.File
import java.io.StringReader
import java.util.Properties

plugins {
    id("com.android.application")
}

// アプリに組み込む設定（どれも秘密ではない）：
//   config.properties（自分の値。Git には入れない。ひな形は config.sample.properties）→ local.properties（手元で上書き）
//   → 環境変数 MS_CLIENT_ID など（クラウドのビルドで上書き）
// Mist のトークン類はアプリに入れない（サインイン後に中継サーバーから受け取る）。
fun loadProps(f: File) = Properties().apply {
    if (f.exists()) load(StringReader(f.readText(Charsets.UTF_8).removePrefix("\uFEFF")))
}
val appProps = Properties().apply {
    putAll(loadProps(rootProject.file("config.properties")))
    putAll(loadProps(rootProject.file("local.properties")))
}
/** "ms.clientId" → 環境変数 MS_CLIENTID ではなく MS_CLIENT_ID のように、ドットと大文字の前を _ にする */
fun envName(key: String) = key.replace(Regex("([a-z])([A-Z])"), "$1_$2").replace('.', '_').uppercase()
fun cfg(key: String, default: String = ""): String =
    (System.getenv(envName(key))?.takeIf { it.isNotBlank() } ?: appProps.getProperty(key) ?: default).trim().ifEmpty { default }
fun cfgString(key: String, default: String = "") =
    "\"" + cfg(key, default).replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// リリース用の署名鍵（クラウドのビルドで環境変数から渡す。なければデバッグ鍵で署名）
val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { File(it).exists() }

android {
    namespace = "jp.demo.mistlocation"
    // Mist SDK 5.0.9 が依存する androidx.core 1.19 は compileSdk 36.1 以上が必要
    compileSdk = 37

    defaultConfig {
        applicationId = "jp.demo.mistlocation"
        minSdk = 26
        targetSdk = 36
        // ビルド番号（クラウドのビルドで自動的に増える）
        versionCode = System.getenv("BUILD_NUMBER")?.toIntOrNull() ?: 1
        versionName = "1.0.${System.getenv("BUILD_NUMBER") ?: "0"}"

        // Entra ID に登録したアプリ、中継サーバーの URL
        buildConfigField("String", "MS_CLIENT_ID", cfgString("ms.clientId"))
        buildConfigField("String", "MS_TENANT_ID", cfgString("ms.tenantId"))
        buildConfigField("String", "MS_SIGNATURE_HASH", cfgString("ms.signatureHash"))
        buildConfigField("String", "API_BASE_URL", cfgString("api.baseUrl"))
        // Teams 未連携時に会議室とみなすゾーン名のキーワード
        buildConfigField("String", "ROOM_KEYWORD", cfgString("demo.roomKeyword", "会議室,Conference,Meeting,Room"))
        // サインイン後にアプリへ戻るためのリダイレクト先（AndroidManifest の BrowserTabActivity で使う）
        manifestPlaceholders["msalSignatureHash"] = cfg("ms.signatureHash", "not-configured")
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = File(keystorePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (keystorePath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    // Mist 屋内位置情報 SDK（Maven Central）
    implementation("com.mist:core-sdk:5.0.9")

    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.appcompat:appcompat:1.7.1")

    // Microsoft 365 サインイン（MSAL）。依存の一部は settings.gradle.kts の Microsoft 公式フィードから取得
    implementation("com.microsoft.identity.client:msal:8.7.0")
}
