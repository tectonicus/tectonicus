import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.api.tasks.WriteProperties
import java.time.ZonedDateTime

plugins {
	application
	id("com.gradleup.shadow") version "9.6.1"
	`maven-publish`
}

version = "2.31"

// Exclude unneeded tasks from CI build
gradle.startParameter.excludedTaskNames.addAll(listOf("jar", "distTar", "distZip", "shadowDistTar"))

java {
	toolchain {
		languageVersion.set(JavaLanguageVersion.of(21))
	}
}

application {
	mainClass.set("tectonicus.TectonicusApp")
}

repositories {
	mavenCentral()
}

dependencies {
	val lwjglVersion = "3.4.3"
	val picocliVersion = "4.7.7"
	val lombokVersion = "1.18.48"
	val junitVersion = "6.1.3"
	val caffeineVersion = "3.3.1"
	val commonsTextVersion = "1.15.0"
	val jomlVersion = "1.10.9"
	val joglVersion = "2.6.0"
    val jacksonVersion = "3.3.0"
	val logbackVersion = "1.6.10"
	val h2Version = "2.5.252"
	val webpImageIoVersion = "0.11.0"
	val biomeExtractorVersion = "2.0.0"
	val jnbtVersion = "2.0.1"
	val hamcrestVersion = "3.0"
	val hash4jVersion = "0.31.0"

	implementation(platform("org.lwjgl:lwjgl-bom:$lwjglVersion"))
    implementation(platform("tools.jackson:jackson-bom:$jacksonVersion"))

	implementation("org.lwjgl:lwjgl")
	implementation("org.lwjgl:lwjgl-opengl")
	implementation("org.lwjgl:lwjgl-egl")
	implementation("org.lwjgl:lwjgl-glfw")
	implementation("org.apache.commons:commons-text:$commonsTextVersion")
	implementation("org.joml:joml:$jomlVersion")
	implementation("info.picocli:picocli:$picocliVersion@jar")
	implementation("org.jogamp.jogl:jogl-all:$joglVersion")
	implementation("tools.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.core:jackson-annotations")
	implementation("ch.qos.logback:logback-classic:$logbackVersion")
	implementation("com.h2database:h2-mvstore:$h2Version")
	implementation("com.github.ben-manes.caffeine:caffeine:$caffeineVersion")
	implementation("com.github.usefulness:webp-imageio:$webpImageIoVersion")
	implementation("org.tectonicus:biome-extractor:$biomeExtractorVersion")
	implementation("org.tectonicus:jnbt:$jnbtVersion")
	implementation("com.dynatrace.hash4j:hash4j:$hash4jVersion")

	runtimeOnly("org.lwjgl:lwjgl::natives-windows")
	runtimeOnly("org.lwjgl:lwjgl-glfw::natives-windows")
	runtimeOnly("org.lwjgl:lwjgl-opengl::natives-windows")
    runtimeOnly("org.lwjgl:lwjgl::natives-windows-arm64")
    runtimeOnly("org.lwjgl:lwjgl-glfw::natives-windows-arm64")
    runtimeOnly("org.lwjgl:lwjgl-opengl::natives-windows-arm64")
	runtimeOnly("org.lwjgl:lwjgl::natives-macos")
	runtimeOnly("org.lwjgl:lwjgl-glfw::natives-macos")
	runtimeOnly("org.lwjgl:lwjgl-opengl::natives-macos")
    runtimeOnly("org.lwjgl:lwjgl::natives-macos-arm64")
    runtimeOnly("org.lwjgl:lwjgl-glfw::natives-macos-arm64")
    runtimeOnly("org.lwjgl:lwjgl-opengl::natives-macos-arm64")
	runtimeOnly("org.lwjgl:lwjgl::natives-linux")
	runtimeOnly("org.lwjgl:lwjgl-glfw::natives-linux")
	runtimeOnly("org.lwjgl:lwjgl-opengl::natives-linux")
    runtimeOnly("org.lwjgl:lwjgl::natives-linux-arm64")
    runtimeOnly("org.lwjgl:lwjgl-glfw::natives-linux-arm64")
    runtimeOnly("org.lwjgl:lwjgl-opengl::natives-linux-arm64")

	compileOnly("org.projectlombok:lombok:$lombokVersion")
	annotationProcessor("org.projectlombok:lombok:$lombokVersion")
	annotationProcessor("info.picocli:picocli-codegen:$picocliVersion")

	testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
	testImplementation("org.hamcrest:hamcrest:$hamcrestVersion")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
	testCompileOnly("org.projectlombok:lombok:$lombokVersion")
	testAnnotationProcessor("org.projectlombok:lombok:$lombokVersion")
}

val gitDescribe = providers.exec {
	commandLine("git", "describe", "--tags", "--always")
}.standardOutput.asText.map { it.trim() }
val buildInfoDir = layout.buildDirectory.dir("generated/build-info")

val buildInfo = tasks.register<WriteProperties>("generateBuildInfo") {
    description = "Generate a build info properties file."
    group = "build"
	destinationFile.set(buildInfoDir.map { it.file("tectonicus.buildInfo") })
	property("buildDateTime", providers.provider { ZonedDateTime.now().toString() })
	property("buildNumber", gitDescribe)
	property("version", version)
}

tasks.named<ShadowJar>("shadowJar") {
	archiveClassifier.set("")

	dependsOn(buildInfo)
	from(buildInfoDir)

	filesMatching("META-INF/*.kotlin_module") {
		duplicatesStrategy = DuplicatesStrategy.INCLUDE
	}

	minimize {
		// LWJGL selects memory backends and native libraries through reflection.
		exclude(dependency("org.lwjgl:.*:.*"))
		exclude(dependency("tools.jackson.core:jackson-databind:.*"))
		exclude(dependency("com.github.ben-manes.caffeine:caffeine:.*"))
		exclude(dependency("org.apache.logging.log4j:log4j-core:.*"))
		exclude(dependency("ch.qos.logback:logback-classic:.*"))
		// ImageIO discovers WebP providers through service files; the plugin uses Kotlin at runtime.
		exclude(dependency("com.github.usefulness:webp-imageio:.*"))
		exclude(dependency("org.jetbrains.kotlin:kotlin-stdlib.*:.*"))
	}
}

distributions {
	named("shadow") {
		distributionBaseName.set(project.name)
		contents {
			from(files("src/main/resources/defaultBlockConfig.xml"))
			from("Docs") {
				include("*.xml", "*.txt")
				exclude("notes.txt")
			}
		}
	}
}

tasks.test {
	useJUnitPlatform()

	// Historical game JARs are supplied locally; changes must invalidate test results.
	listOf("MINECRAFT_ALPHA_120_JAR", "MINECRAFT_BETA_13_JAR", "MINECRAFT_BETA_181_JAR", "MINECRAFT_1_0_JAR").forEach { name ->
		val jar = providers.environmentVariable(name).filter { it.isNotBlank() }
		inputs.property(name, jar.orElse(""))
		if (jar.isPresent) {
			inputs.file(jar).withPropertyName("${name}_contents")
		}
	}
}
