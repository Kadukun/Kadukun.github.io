plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kadu.ilha"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kadu.ilha"
        minSdk = 29
        targetSdk = 35
        versionCode = 7
        versionName = "1.5.1"
    }

    // Chave fixa: assim as próximas versões instalam por cima, sem desinstalar.
    signingConfigs {
        create("ilha") {
            storeFile = file("ilha.keystore")
            storePassword = "ilha1234"
            keyAlias = "ilha"
            keyPassword = "ilha1234"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    // lite     = sem leitura de notificações (instala sem o bloqueio do Play Protect)
    // completo = com pop-ups de notificação e controle de música
    flavorDimensions += "versao"
    productFlavors {
        create("lite") {
            dimension = "versao"
            buildConfigField("boolean", "NOTIFICATIONS", "false")
        }
        create("completo") {
            dimension = "versao"
            buildConfigField("boolean", "NOTIFICATIONS", "true")
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("ilha")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("ilha")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // Sem bibliotecas extras: só o Android puro + Kotlin.
}
