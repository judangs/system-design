import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.spring") version "2.4.21"
    kotlin("plugin.jpa") version "2.4.21"
    id("org.springframework.boot") version "4.2.0"
}

group = "org.study"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

val kotestVersion = "6.2.6"

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("io.kotest:kotest-runner-junit6:$kotestVersion")
    testImplementation("io.kotest:kotest-assertions-core:$kotestVersion")
    testImplementation("io.kotest:kotest-extensions-spring:$kotestVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform {
        includeEngines("kotest")
    }
    val liveTests = listOf("TICKET_TEST_POSTGRES", "TICKET_TEST_COMPOSE", "TICKET_QUEUE_REDIS_IT", "TICKET_TEST_EVENTS", "TICKET_TEST_K8S")
        .associateWith { providers.environmentVariable(it).orElse("") }
    liveTests.forEach { (flag, value) -> inputs.property(flag, value) }
    outputs.upToDateWhen { liveTests.values.none { it.get() == "1" } }
    inputs.files("../docker-compose.yml", "../infra/nginx/default.conf", "../scripts/capacity.py")
    inputs.files(fileTree("../deploy/k8s") { include("*.yaml") })
}

tasks.register("story_report") {
    group = "verification"
    description = "Kotest 시나리오를 실행하고 Gradle HTML 보고서를 생성합니다."
    dependsOn(tasks.test)
}
