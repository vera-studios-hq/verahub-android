// What every SDK library shares: the Android and Kotlin levels apps can build with, warnings as
// errors, formatting, the tests' access to the repository's spec and fixtures, and its publication
// with sources and javadoc, as Maven Central requires.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
  id("com.android.library")
  id("com.ncorti.ktfmt.gradle")
  `maven-publish`
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

group = "io.verahub"
version = providers.gradleProperty("verahub.version").get()

android {
  compileSdk = 36
  defaultConfig {
    minSdk = 26
    // Apps need no newer SDK to compile against these than the oldest Android they run on.
    aarMetadata { minCompileSdk = 26 }
    consumerProguardFiles("consumer-rules.pro")
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }
  testOptions {
    unitTests.all {
      it.systemProperty("verahub.root", rootDir.absolutePath)
      it.systemProperty("verahub.version", version.toString())
      it.environment("VERAHUB_API_URL", System.getenv("VERAHUB_API_URL") ?: "")
      it.environment("VERAHUB_API_KEY", System.getenv("VERAHUB_API_KEY") ?: "")
    }
  }
  lint {
    warningsAsErrors = true
    abortOnError = true
    checkTestSources = false
    // The SDK declares the lowest versions of its dependencies on purpose; an app's newer ones win.
    // Whether a newer Gradle or Android Gradle plugin exists depends on the day, not the commit, so
    // it would fail any commit sooner or later.
    disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
  }
  publishing {
    singleVariant("release") {
      withSourcesJar()
      withJavadocJar()
    }
  }
}

kotlin {
  explicitApi()
  coreLibrariesVersion = libs.findVersion("kotlin-stdlib").get().requiredVersion
  compilerOptions {
    jvmTarget = JvmTarget.JVM_1_8
    // The lowest the compiler offers, so apps on older Kotlin can read the SDK's classes.
    languageVersion = KotlinVersion.KOTLIN_2_0
    apiVersion = KotlinVersion.KOTLIN_2_0
    allWarningsAsErrors = true
    freeCompilerArgs.addAll(
      // Data classes with an internal constructor keep their `copy` internal.
      "-Xconsistent-data-class-copy-visibility",
      // Language version 2.0 is deprecated in this compiler, and kept on purpose.
      "-Xsuppress-version-warnings",
    )
    optIn.add("io.verahub.sdk.InternalVeraHubApi")
  }
}

ktfmt { googleStyle() }

dependencies {
  "testImplementation"(libs.findLibrary("kotlin-test").get())
  "testImplementation"(libs.findLibrary("junit").get())
  "testImplementation"(libs.findLibrary("kotlinx-coroutines-test").get())
}

publishing {
  publications {
    register<MavenPublication>("release") {
      artifactId = project.name
      // The module's build file sets its description after this plugin applied; Maven Central
      // refuses a POM without one.
      afterEvaluate {
        from(components["release"])
        pom.description = project.description
      }
      pom {
        name = project.name
        url = "https://github.com/vera-studios-hq/verahub-android"
        licenses {
          license {
            name = "MIT"
            url = "https://github.com/vera-studios-hq/verahub-android/blob/main/LICENSE"
          }
        }
        organization {
          name = "Vera Studios GmbH"
        }
        developers {
          developer {
            name = "Vera Studios GmbH"
            organization = "Vera Studios GmbH"
            url = "https://github.com/vera-studios-hq/verahub-android"
          }
        }
        scm {
          url = "https://github.com/vera-studios-hq/verahub-android"
          connection = "scm:git:https://github.com/vera-studios-hq/verahub-android.git"
          developerConnection = "scm:git:ssh://git@github.com/vera-studios-hq/verahub-android.git"
        }
      }
    }
  }
  repositories {
    // `publishAllPublicationsToLocalRepository` writes here, for the checks of what is published.
    maven {
      name = "local"
      url = uri(rootProject.layout.buildDirectory.dir("repository"))
    }
  }
}
