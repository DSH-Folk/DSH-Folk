@file:Suppress("UnstableApiUsage")

import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * 内置扩展：工作流引擎、校验、审批、蓝图编辑器与工作流页面。
 *
 * ## 插件声明只有 agp.lib
 *
 * AGP 9 起 android 插件已内置 Kotlin 支持，再应用 `org.jetbrains.kotlin.android`
 * 会被直接判错。这条与 :ext-api 一致（那边是踩过 CI 才对的）。
 *
 * ## 依赖方向（单向无环）
 *
 * 只依赖 :ext-api 与 :core-kernel。**禁止**横向依赖其它 :ext-* 模块 ——
 * 需要别的模块的能力时，走 :ext-api 的 Seam 接口 + ExtensionServiceRegistry.resolve()。
 */
plugins {
    alias(libs.plugins.agp.lib)
    alias(libs.plugins.kotlin.compose.compiler)
}

val androidCompileSdkVersion: Int by rootProject.extra
val androidMinSdkVersion: Int by rootProject.extra

android {
    namespace = "me.bmax.apatch.workflow"
    compileSdk = androidCompileSdkVersion

    defaultConfig {
        minSdk = androidMinSdkVersion
    }

    buildFeatures {
        compose = true
    }
}

// 与 :app 完全一致的 JDK/Kotlin 目标：产物进同一个 APK，目标版本不一致会在
// dex 合并时报「class file has wrong version」。
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

dependencies {
    implementation(project(":ext-api"))
    implementation(project(":core-res"))
    implementation(project(":core-kernel"))
    implementation(platform(libs.androidx.compose.bom))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.core)

    // 单测：Batch B 起每个模块都要有真正的测试（熔断、迁移幂等、路径穿越、加密往返、
    // 工作流环检测、能力路由）。整个仓库此前零单测，这是从 0 开始的那一步。
    testImplementation(libs.junit)

    // org.json 是 Android SDK 内置的，JVM 单测里**只有空桩**（方法返回 null/0）。
    // 而 WorkflowModels 的解析全靠 JSONObject/JSONArray —— 不补真实实现，
    // 任何走 definitionFromJson 的测试都会拿到 null，看起来像"样例坏了"。
    // 用 org.json:json 这份官方参考实现（与 Android 的 API 兼容）顶上。
    testImplementation(libs.json)
}
