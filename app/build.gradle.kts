import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun loadPropertiesFile(file: File): Properties {
    val props = Properties()
    if (file.isFile) {
        file.inputStream().use { props.load(it) }
    }
    return props
}

val configProps = loadPropertiesFile(rootProject.file("config.properties"))
val localProps = loadPropertiesFile(rootProject.file("local.properties"))
val keystoreProps = loadPropertiesFile(rootProject.file("keystore.properties"))

fun readConfigValue(key: String): String {
    val envVal = System.getenv(key)?.trim()
    if (!envVal.isNullOrEmpty()) return envVal
    val cfgVal = configProps.getProperty(key)?.trim()
    if (!cfgVal.isNullOrEmpty()) return cfgVal
    val localVal = localProps.getProperty(key)?.trim()
    if (!localVal.isNullOrEmpty()) return localVal
    return ""
}

fun escapeBuildConfigString(value: String): String {
    return value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "")
}

val gitnodesScheme = readConfigValue("GITNODES_SCHEME")
val gitnodesBaseHost = readConfigValue("GITNODES_BASE_HOST")
val gitnodesAllowedHosts = readConfigValue("GITNODES_ALLOWED_HOSTS")
val gitnodesDocsHost = readConfigValue("GITNODES_DOCS_HOST")
val gitnodesApiHost = readConfigValue("GITNODES_API_HOST")
val gitnodesRepoSlug = readConfigValue("GITNODES_REPO_SLUG")
val gitnodesNavPaths = readConfigValue("GITNODES_NAV_PATHS")
val gitnodesBannerSelectors = readConfigValue("GITNODES_BANNER_SELECTORS")

val hasDeepLinkHost =
    gitnodesScheme.equals("https", ignoreCase = true) && gitnodesBaseHost.isNotBlank()

abstract class GenerateDeepLinkManifestTask : DefaultTask() {
    @get:Input
    abstract val scheme: Property<String>

    @get:Input
    abstract val host: Property<String>

    @get:OutputFile
    abstract val outputManifest: RegularFileProperty

    @TaskAction
    fun generate() {
        val s = scheme.get()
        val h = host.get()
        val content = """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application>
                    <activity android:name="moe.rgsekai.gitnodes.ui.MainActivity">
                        <intent-filter android:autoVerify="false">
                            <action android:name="android.intent.action.VIEW" />
                            <category android:name="android.intent.category.DEFAULT" />
                            <category android:name="android.intent.category.BROWSABLE" />
                            <data android:scheme="$s" android:host="$h" />
                        </intent-filter>
                    </activity>
                </application>
            </manifest>
        """.trimIndent()
        outputManifest.get().asFile.apply {
            parentFile?.mkdirs()
            writeText(content)
        }
    }
}

android {
    namespace = "moe.rgsekai.gitnodes"
    compileSdk = 36

    defaultConfig {
        applicationId = "moe.rgsekai.gitnodes"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        buildConfigField("String", "GITNODES_SCHEME", "\"${escapeBuildConfigString(gitnodesScheme)}\"")
        buildConfigField("String", "GITNODES_BASE_HOST", "\"${escapeBuildConfigString(gitnodesBaseHost)}\"")
        buildConfigField("String", "GITNODES_ALLOWED_HOSTS", "\"${escapeBuildConfigString(gitnodesAllowedHosts)}\"")
        buildConfigField("String", "GITNODES_DOCS_HOST", "\"${escapeBuildConfigString(gitnodesDocsHost)}\"")
        buildConfigField("String", "GITNODES_API_HOST", "\"${escapeBuildConfigString(gitnodesApiHost)}\"")
        buildConfigField("String", "GITNODES_REPO_SLUG", "\"${escapeBuildConfigString(gitnodesRepoSlug)}\"")
        buildConfigField("String", "GITNODES_NAV_PATHS", "\"${escapeBuildConfigString(gitnodesNavPaths)}\"")
        buildConfigField("String", "GITNODES_BANNER_SELECTORS", "\"${escapeBuildConfigString(gitnodesBannerSelectors)}\"")

        manifestPlaceholders["gitnodesScheme"] = gitnodesScheme
        manifestPlaceholders["gitnodesBaseHost"] = gitnodesBaseHost
    }

    signingConfigs {
        val storeFilePath = System.getenv("ORBIT_KEYSTORE_PATH")
            ?: System.getenv("KEYSTORE_PATH")
            ?: keystoreProps.getProperty("storeFile")
        val storePass = System.getenv("ORBIT_KEYSTORE_PASSWORD")
            ?: System.getenv("KEYSTORE_PASSWORD")
            ?: keystoreProps.getProperty("storePassword")
        val alias = System.getenv("ORBIT_KEY_ALIAS")
            ?: System.getenv("KEY_ALIAS")
            ?: keystoreProps.getProperty("keyAlias")
        val keyPass = System.getenv("ORBIT_KEY_PASSWORD")
            ?: System.getenv("KEY_PASSWORD")
            ?: keystoreProps.getProperty("keyPassword")

        if (!storeFilePath.isNullOrBlank() &&
            !storePass.isNullOrBlank() &&
            !alias.isNullOrBlank() &&
            !keyPass.isNullOrBlank()
        ) {
            val ksFile = rootProject.file(storeFilePath)
            if (ksFile.isFile) {
                create("release") {
                    storeFile = ksFile
                    storePassword = storePass
                    keyAlias = alias
                    keyPassword = keyPass
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

if (hasDeepLinkHost) {
    androidComponents {
        onVariants { variant ->
            val taskName = "generate${variant.name.replaceFirstChar { it.uppercase() }}DeepLinkManifest"
            val taskProvider = tasks.register<GenerateDeepLinkManifestTask>(taskName) {
                scheme.set(gitnodesScheme)
                host.set(gitnodesBaseHost)
                outputManifest.set(
                    layout.buildDirectory.file("generated/deeplink/${variant.name}/AndroidManifest.xml")
                )
            }
            variant.sources.manifests.addGeneratedManifestFile(
                taskProvider,
                GenerateDeepLinkManifestTask::outputManifest
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.biometric:biometric:1.1.0")
}
