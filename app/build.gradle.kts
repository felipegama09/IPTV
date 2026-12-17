plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "br.gamaflix"
    compileSdk = 35

    defaultConfig {
        applicationId = "br.gamaflix"
        minSdk = 23 // exigido pela biblioteca de pagamento do Google Play
        targetSdk = 34
        versionCode = 3
        versionName = "3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures { buildConfig = true }

    // Duas versões do mesmo app:
    //  - play: a que vai para a Play Store. Cobra (teste de 5 dias, anual ou vitalício) e vem sem lista.
    //  - pessoal: para instalar por ADB na sua TV. Não cobra e já vem com a sua lista M3U.
    // Aparelho: tv (controle remoto, paisagem) ou mobile (toque, retrato, menu inferior).
    flavorDimensions += listOf("device", "dist")
    productFlavors {
        create("tv") {
            dimension = "device"
            buildConfigField("boolean", "MOBILE", "false")
        }
        create("mobile") {
            dimension = "device"
            buildConfigField("boolean", "MOBILE", "true")
        }
        create("play") {
            dimension = "dist"
            buildConfigField("boolean", "REQUIRE_PURCHASE", "true")
            buildConfigField("String", "DEFAULT_M3U", "\"\"")
        }
        create("pessoal") {
            dimension = "dist"
            buildConfigField("boolean", "REQUIRE_PURCHASE", "false")
            buildConfigField(
                "String", "DEFAULT_M3U",
                "\"http://vinagre.one/get.php?username=46948969&password=195913&type=m3u_plus&output=ts\""
            )
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Assinado com a chave de debug para poder instalar por ADB sem configurar keystore.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")

    implementation("io.coil-kt:coil:2.7.0")
    // Pagamentos pelo Google Play (assinatura anual com teste grátis e compra vitalícia)
    implementation("com.android.billingclient:billing:9.2.1")

    // Testes automáticos no emulador (não entram no APK)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
