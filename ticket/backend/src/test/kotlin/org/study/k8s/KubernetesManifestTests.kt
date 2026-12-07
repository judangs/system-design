package org.study.k8s

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import kotlin.math.ceil
import org.study.infra.ComposeStack
import org.yaml.snakeyaml.Yaml
import tools.jackson.databind.JsonNode

class KubernetesManifestTests : BehaviorSpec() {
    init {
        given("Kubernetes용 앱과 데이터 저장소 매니페스트가 있다") {
            `when`("앱 Deployment와 Service의 포트와 프로브를 확인한다") {
                then("Service는 앱으로 연결되고 readiness와 liveness는 서로 다른 포트를 확인한다") {
                    val deployment = resource("app.yaml", "Deployment", "ticket")
                    val service = resource("app.yaml", "Service", "ticket")
                    val pod = deployment.path("spec").path("template")
                    withClue("Deployment 복제본 수는 HPA가 관리한다") { (deployment.path("spec").has("replicas")).shouldBe(false) }
                    assertSelects(deployment.path("spec").path("selector").path("matchLabels"), pod)
                    assertSelects(service.path("spec").path("selector"), pod)

                    val app = firstContainer(deployment)
                    val ports = app.path("ports").associate { it.path("name").asString() to it.path("containerPort").asInt() }
                    fun probePort(name: String): Int {
                        val httpGet = app.path(name).path("httpGet")
                        withClue(name) { httpGet.path("path").asString().shouldBe("/health") }
                        val port = httpGet.path("port").asString()
                        return port.toIntOrNull() ?: requireNotNull(ports[port]) { "$name has no matching named port" }
                    }
                    probePort("startupProbe").shouldBe(8080)
                    probePort("livenessProbe").shouldBe(8080)
                    probePort("readinessProbe").shouldBe(9091)
                    env(app, "MANAGEMENT_ENDPOINT_HEALTH_GROUP_LIVENESS_ADDITIONALPATH").path("value").asString().shouldBe("server:/health")
                    env(app, "MANAGEMENT_ENDPOINT_HEALTH_GROUP_READINESS_ADDITIONALPATH").path("value").asString().shouldBe("management:/health")
                    val readiness = env(app, "MANAGEMENT_ENDPOINT_HEALTH_GROUP_READINESS_INCLUDE").path("value").asString()
                    readiness.split(',').map(String::trim).toSet().shouldBe(setOf("readinessState", "db"))
                    service.path("spec").path("type").asString().shouldBe("NodePort")
                    val servicePorts = service.path("spec").path("ports").toList()
                    servicePorts.map { it.path("port").asInt() }.shouldBe(listOf(8080))
                    servicePorts.single().path("name").asString().shouldBe("http")
                    val target = servicePorts.single().path("targetPort").asString()
                    (target.toIntOrNull() ?: ports[target]).shouldBe(8080)

                    val resources = app.path("resources")
                    for (kind in listOf("requests", "limits")) {
                        for (dimension in listOf("cpu", "memory")) {
                            withClue("앱의 $kind.$dimension 설정이 없다") { resources.path(kind).path(dimension).asString().isNotBlank().shouldBe(true) }
                        }
                    }
                    assertSecretReference(app, "SPRING_DATASOURCE_PASSWORD", "postgres-password")
                    assertSecretReference(app, "TICKET_QUEUE_SIGNING_SECRET", "queue-signing-secret")
                    assertSecretReference(app, "TICKET_MOCK_PAYMENT_CALLBACK_TOKEN", "mock-payment-token")
                    (env(app, "SPRING_DATASOURCE_URL").path("value").asString().startsWith("jdbc:postgresql://postgres:5432/")).shouldBe(true)
                    env(app, "SPRING_DATA_REDIS_HOST").path("value").asString().shouldBe("redis")
                }
            }

            `when`("PostgreSQL과 Redis의 배포 구성을 확인한다") {
                then("둘 다 내부 Service와 PVC를 사용하는 StatefulSet으로 실행한다") {
                    val postgres = assertStatefulStore("postgres", 5432)
                    val redis = assertStatefulStore("redis", 6379)
                    assertSecretReference(postgres, "POSTGRES_PASSWORD", "postgres-password")
                    withClue("Redis에 AOF 영속성 설정이 필요하다") { (Regex("--appendonly\\s+yes\\b").containsMatchIn(arguments(redis))).shouldBe(true) }
                }
            }

            `when`("HPA의 CPU 목표와 스케일 범위를 확인한다") {
                then("CPU 70%를 목표로 1개에서 3개까지 조정하고 축소 안정화 시간을 둔다") {
                    val spec = resource("hpa.yaml", "HorizontalPodAutoscaler", "ticket").path("spec")
                    spec.path("scaleTargetRef").path("apiVersion").asString().shouldBe("apps/v1")
                    spec.path("scaleTargetRef").path("kind").asString().shouldBe("Deployment")
                    spec.path("scaleTargetRef").path("name").asString().shouldBe("ticket")
                    spec.path("minReplicas").asInt().shouldBe(1)
                    spec.path("maxReplicas").asInt().shouldBe(3)
                    val cpu = spec.path("metrics").find { it.path("type").asString() == "Resource" && it.path("resource").path("name").asString() == "cpu" }
                    withClue("HPA에 CPU 자원 지표가 없다") { cpu.shouldNotBeNull() }
                    cpu!!.path("resource").path("target").path("type").asString().shouldBe("Utilization")
                    cpu.path("resource").path("target").path("averageUtilization").asInt().shouldBe(70)
                    spec.path("behavior").path("scaleDown").path("stabilizationWindowSeconds").asInt().shouldBe(60)
                }
            }

            `when`("HPA 최대 복제본과 롤링 배포의 추가 Pod를 함께 계산한다") {
                then("PostgreSQL 연결 예산을 넘지 않는다") {
                    val app = resource("app.yaml", "Deployment", "ticket")
                    val database = firstContainer(resource("postgres.yaml", "StatefulSet", "postgres"))
                    val hpa = resource("hpa.yaml", "HorizontalPodAutoscaler", "ticket")
                    val pool = env(firstContainer(app), "SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE").path("value").asInt()
                    val maxReplicas = hpa.path("spec").path("maxReplicas").asInt()
                    val maxSurge = app.path("spec").path("strategy").path("rollingUpdate").path("maxSurge").asString()
                    val surge = if (maxSurge.endsWith("%")) ceil(maxReplicas * maxSurge.dropLast(1).toDouble() / 100).toInt()
                        else requireNotNull(maxSurge.toIntOrNull()) { "Deployment maxSurge must be explicit" }
                    val settings = arguments(database)
                    fun dbSetting(key: String): Int? = Regex("\\b$key=(\\d+)\\b").find(settings)?.groupValues?.get(1)?.toInt()
                    val dbMax = requireNotNull(dbSetting("max_connections")) { "PostgreSQL max_connections must be explicit" }
                    val reserved = dbSetting("superuser_reserved_connections") ?: 3
                    pool.shouldBe(10)
                    dbMax.shouldBe(100)
                    surge.shouldBe(1)
                    (maxReplicas > 0 && reserved in 0 until dbMax).shouldBe(true)
                    val steady = maxReplicas * pool
                    val rolling = (maxReplicas + surge) * pool
                    val usable = dbMax - reserved
                    withClue("앱 연결 수는 평소 ${steady}개, 롤링 배포 중 ${rolling}개다. PostgreSQL에서 사용할 수 있는 연결은 ${usable}개다") { (rolling <= usable).shouldBe(true) }
                }
            }
        }
    }

    private fun assertStatefulStore(name: String, port: Int): JsonNode {
        val statefulSet = resource("$name.yaml", "StatefulSet", name)
        val service = resource("$name.yaml", "Service", name)
        val spec = statefulSet.path("spec")
        val pod = spec.path("template")
        spec.path("replicas").asInt().shouldBe(1)
        assertSelects(spec.path("selector").path("matchLabels"), pod)
        assertSelects(service.path("spec").path("selector"), pod)
        (service.path("spec").path("ports").any { it.path("port").asInt() == port }).shouldBe(true)
        (service.path("spec").path("type").asString() in setOf("NodePort", "LoadBalancer", "ExternalName")).shouldBe(false)
        val claims = spec.path("volumeClaimTemplates").associate { it.path("metadata").path("name").asString() to it }
        val container = firstContainer(statefulSet)
        val dataMount = container.path("volumeMounts").find { claims.containsKey(it.path("name").asString()) }
        withClue("${name}에 StatefulSet PVC를 쓰는 볼륨 마운트가 없다") { dataMount.shouldNotBeNull() }
        val claim = claims.getValue(dataMount!!.path("name").asString()).path("spec")
        (claim.path("accessModes").any { it.asString() == "ReadWriteOnce" }).shouldBe(true)
        (claim.path("resources").path("requests").path("storage").asString().isNotBlank()).shouldBe(true)
        return container
    }

    private fun assertSelects(selector: JsonNode, pod: JsonNode) {
        val labels = pod.path("metadata").path("labels")
        withClue("레이블 셀렉터가 비어 있다") { (selector.isObject && !selector.isEmpty).shouldBe(true) }
        for ((key, value) in selector.properties()) withClue("셀렉터 $key") { labels.path(key).shouldBe(value) }
    }

    private fun assertSecretReference(container: JsonNode, variable: String, key: String) {
        val reference = env(container, variable).path("valueFrom").path("secretKeyRef")
        withClue(variable) { reference.path("name").asString().shouldBe("ticket-secrets") }
        withClue(variable) { reference.path("key").asString().shouldBe(key) }
    }

    private fun firstContainer(resource: JsonNode): JsonNode = resource.path("spec").path("template").path("spec").path("containers").path(0)

    private fun arguments(container: JsonNode): String =
        (container.path("command").toList() + container.path("args").toList()).joinToString(" ") { it.asString() }

    private fun env(container: JsonNode, variable: String): JsonNode =
        requireNotNull(container.path("env").find { it.path("name").asString() == variable }) { "missing env $variable" }

    private fun resource(file: String, kind: String, name: String): JsonNode {
        val path = ComposeStack.root.resolve("deploy/k8s/$file")
        withClue("deploy/k8s/$file 파일이 없다") { Files.isRegularFile(path).shouldBe(true) }
        return Files.newBufferedReader(path).use { reader ->
            Yaml().loadAll(reader).filterNotNull().map {
                ComposeStack.mapper.valueToTree<JsonNode>(it)
            }.singleOrNull { it.path("kind").asString() == kind && it.path("metadata").path("name").asString() == name }
        } ?: throw AssertionError("$file lacks $kind/$name")
    }
}
