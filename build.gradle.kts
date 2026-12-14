plugins {
    id("com.android.application") version "8.6.1" apply false
    kotlin("android") version "2.0.21" apply false
    kotlin("jvm") version "2.0.21" apply false
    kotlin("plugin.serialization") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.28" apply false
    id("com.google.dagger.hilt.android") version "2.52" apply false
}

tasks.register("checkArchitecture") {
    doLast {
        subprojects.forEach { module ->
            val allowed = when (module.name) {
                "app" -> setOf("core", "providers", "integrations", "workspace")
                "core" -> emptySet()
                else -> setOf("core")
            }
            module.configurations.flatMap { it.dependencies }.forEach { dep ->
                if (dep is ProjectDependency) check(dep.name in allowed) { "Forbidden dependency $module -> $dep" }
                check(dep.version?.contains('+') != true && dep.version?.contains("SNAPSHOT") != true) { "Floating dependency $dep" }
            }
            if (module.name != "app") module.fileTree("src/main").matching { include("**/*.kt") }.forEach {
                check(!Regex("(?m)^import android[x]?\\.").containsMatchIn(it.readText())) { "Android dependency in $it" }
            }
        }
    }
}
