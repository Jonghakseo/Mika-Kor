// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
import com.google.protobuf.gradle.*

plugins {
    alias(libs.plugins.protobuf)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // The sandbox path contract tests live in testFixtures, so app's AndroidSandbox runs the same set
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

val traceSchemas by configurations.creating { isTransitive = false }
val extractTraceSchemas by tasks.registering(Sync::class) {
    from({ zipTree(traceSchemas.singleFile) }) {
        include("opentelemetry/proto/common/v1/common.proto", "opentelemetry/proto/resource/v1/resource.proto",
            "opentelemetry/proto/trace/v1/trace.proto", "opentelemetry/proto/collector/trace/v1/trace_service.proto")
    }
    into(layout.buildDirectory.dir("trace-schemas"))
}
sourceSets.main { proto.srcDir(extractTraceSchemas) }
protobuf {
    protoc { artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}" }
    generateProtoTasks {
        all().configureEach { builtins { named("java") { option("lite") } } }
    }
}

dependencies {
    implementation(libs.protobuf.lite)
    traceSchemas(libs.otel.proto)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.commons.compress)
    // Parses the YAML header of SKILL.md when importing skills from elsewhere (block text, nested metadata, multi-line lists)
    implementation(libs.snakeyaml.engine)
    // Converts HTML to readable text (title, body, links) when web_fetch fetches a page directly
    implementation(libs.jsoup)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    // TLS 1.3 and exported keying material in tests: uses the same TLS implementation as the Android platform, on the test classpath only
    testImplementation(libs.conscrypt.openjdk.uber)
    testFixturesImplementation(libs.junit)
    // Mini app databases use sqlite-jdbc on the JVM instead of Android's SQLite; JdbcSqlDb is in testFixtures, so app tests can use it too
    testImplementation(libs.sqlite.jdbc)
    testFixturesImplementation(libs.sqlite.jdbc)
    // Sample mini apps (MiniAppSamples) take their manifest and UI from the example JSON of a built-in skill; it is the same library core uses
    testFixturesImplementation(libs.kotlinx.serialization.json)
}

// Resource directories can't be listed at runtime: at build time scan the headers of knowledge/apps, knowledge/sites and skills, validate them, and generate the index resource; a failed validation fails the build
val knowledgeIndex by tasks.registering(JavaExec::class) {
    val resources = file("src/main/resources")
    val out = layout.buildDirectory.dir("generated/knowledge-index")
    inputs.dir(resources.resolve("knowledge")).withPropertyName("knowledge")
    inputs.dir(resources.resolve("skills")).withPropertyName("skills")
    outputs.dir(out)
    classpath = sourceSets.main.get().output.classesDirs + configurations.runtimeClasspath.get()
    mainClass.set("com.wangzan101.mika.core.learn.knowledge.KnowledgeIndex")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(resources.absolutePath, out.get().file("knowledge/index.json").asFile.absolutePath)
    })
}
sourceSets.main { resources.srcDir(knowledgeIndex) }

// The lists in README that change (built-in knowledge, provider presets) are regenerated from their source, see ReadmeSections in testFixtures; ReadmeSectionsTest keeps both sides consistent
val updateReadme by tasks.registering(JavaExec::class) {
    group = "documentation"
    description = "重新生成 README.md、docs/readme/README.zh-CN.md 里 generated 标记之间的段落"
    classpath = sourceSets["testFixtures"].runtimeClasspath
    mainClass.set("com.wangzan101.mika.core.docs.ReadmeSections")
    args(rootProject.projectDir.absolutePath)
    outputs.upToDateWhen { false }
}

// Runs "Sign in with ChatGPT" end to end against OpenAI's real service on a desktop (sign-in, model listing, Responses, tool calls, token refresh), see docs/dev/chatgpt-signin-check.md.
// A separate source set: not part of core's output, nor of app
val chatgptCheck by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[chatgptCheck.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[chatgptCheck.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

val chatgptSignInCheck by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "用 App 的登录代码对着 OpenAI 走一遍 ChatGPT 登录;-Ptimeout=<秒> -Pmodel=<slug> -Pkeep"
    classpath = chatgptCheck.runtimeClasspath
    mainClass.set("com.wangzan101.mika.core.model.chatgpt.check.ChatGptSignInCheckKt")
    args(listOfNotNull(
        providers.gradleProperty("timeout").orNull?.let { "--timeout=$it" },
        providers.gradleProperty("model").orNull?.let { "--model=$it" },
        if (providers.gradleProperty("keep").isPresent) "--keep" else null,
    ))
    outputs.upToDateWhen { false }
}

// Tests that read repository files outside core (docs, README, app sources and resources, eval task sets). A separate task, the only one with these inputs:
// when only app or docs change, core's other tests stay UP-TO-DATE and don't all rerun. test depends on it, so ./gradlew :core:test still runs everything.
val repoTestClasses = listOf(
    "**/core/DocsConsistencyTest*",
    "**/core/RepoRulesTest*",
    "**/docs/ReadmeSectionsTest*",
    "**/docs/ReadmeTranslationsTest*",
    "**/capability/PackageDependencyTest*",
    "**/action/SingleEntryTest*",
    "**/prompt/RegexPortabilityTest*",
    "**/general/MemoryRequestsTest*",
    "**/eval/TaskSetTest*",
    "**/eval/RescoreEvalRun*",
)

val repoTest by tasks.registering(Test::class) {
    group = "verification"
    description = "读仓库文档、README、app 源码和评测任务集的一致性测试"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    // testFixtures puts core's jar at the front of the test classpath; put the directories first so tests that read resources by directory can find the files
    classpath = sourceSets.main.get().output + sourceSets.test.get().runtimeClasspath
    include(repoTestClasses)
    // TaskSetTest reads the eval task set at the repository root
    inputs.dir(rootProject.file("eval")).withPropertyName("evalTasks")
    // DocsConsistencyTest and ReadmeTranslationsTest read the repository docs (the root README.md; the translations into each language under docs/readme/ are in docs) and check them against app's sources; rerun when the docs or app sources change
    inputs.files(rootProject.file("README.md"), rootProject.file("tools/sandbox/README.md")).withPropertyName("docsFiles")
    inputs.dir(rootProject.file("docs")).withPropertyName("docsDir")
    inputs.dir(rootProject.file("app/src")).withPropertyName("appSources")
    // RepoRulesTest also reads core sources, app's namespace, third-party attributions, companion programs and the tools directory, and the list of git-tracked files
    inputs.dir(file("src/main/kotlin")).withPropertyName("coreSources")
    inputs.file(rootProject.file("app/build.gradle.kts")).withPropertyName("appBuildScript")
    inputs.dir(rootProject.file("licenses")).withPropertyName("licenses")
    inputs.files(fileTree(rootProject.projectDir) { include("companions/**", "tools/**", "plugins/**"); exclude("**/build/**", "**/node_modules/**", "**/__pycache__/**") })
        .withPropertyName("otherSources")
    rootProject.file(".git/index").takeIf { it.isFile }?.let { inputs.file(it).withPropertyName("gitIndex") }
    // updateReadme rewrites README first; tests in the same build must read the rewritten one
    mustRunAfter(updateReadme)
}

tasks.test {
    // The cross-language CLI contract is run explicitly by cliTest; plain JVM tests don't require Python to be installed on the computer.
    exclude("**/RemoteCliContractTest*")
    // The real-gateway cross-language test is run explicitly; ordinary JVM tests don't require Go to be installed.
    exclude("**/RelayGatewayIntegrationTest*")
    // Tests that read repository files belong to repoTest (see above)
    exclude(repoTestClasses)
    dependsOn(repoTest)
    // testFixtures puts core's jar at the front of the test classpath; put the directories first so tests that read resources by directory can find the files
    classpath = sourceSets.main.get().output + classpath
    // updateReadme rewrites README first; tests in the same build must read the rewritten one
    mustRunAfter(updateReadme)
    // Golden message sequences for loop scenarios; regenerated with -PupdateSnapshots (see LoopSnapshot)
    systemProperty("mika.snapshotDir", file("src/test/resources/loop-snapshots").absolutePath)
    // Golden files of the prompt surface (system prompt, tool definitions, feedback text); likewise regenerated with -PupdateSnapshots (see PromptSurface)
    systemProperty("mika.promptSurfaceDir", file("src/test/resources/prompt-surface").absolutePath)
    val updateSnapshots = project.hasProperty("updateSnapshots")
    inputs.property("updateSnapshots", updateSnapshots)
    if (updateSnapshots) {
        systemProperty("mika.updateSnapshots", "true")
        outputs.upToDateWhen { false }
    }
}

val relayGatewayBinary = tasks.register<Exec>("relayGatewayBinary") {
    group = "verification"
    description = "构建自托管远程 MCP 网关,供跨语言集成测试使用"
    val output = layout.buildDirectory.file("relay-check/mika-relay")
    workingDir(rootProject.file("companions/relay"))
    inputs.files(fileTree(rootProject.file("companions/relay")) { include("*.go", "go.mod", "go.sum", "web/**") })
    outputs.file(output)
    environment("GOCACHE", rootProject.layout.buildDirectory.dir("go-cache").get().asFile.absolutePath)
    doFirst { output.get().asFile.parentFile.mkdirs() }
    commandLine("go", "build", "-trimpath", "-o", output.get().asFile.absolutePath, ".")
}

tasks.register<Test>("relayTest") {
    group = "verification"
    description = "真实 Go 网关连接 Kotlin 手机隧道,验证远程 CLI / MCP 全链路"
    dependsOn(relayGatewayBinary)
    inputs.file(layout.buildDirectory.file("relay-check/mika-relay")).withPropertyName("relayGatewayBinary")
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    include("**/RelayGatewayIntegrationTest*")
    systemProperty("mika.relayBinary", layout.buildDirectory.file("relay-check/mika-relay").get().asFile.absolutePath)
}

val cliContractTest by tasks.registering(Test::class) {
    group = "verification"
    description = "真实 Python CLI 对接 Kotlin 任务 API,核对只走 /api/v1"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.main.get().output + sourceSets.test.get().runtimeClasspath
    include("**/RemoteCliContractTest*")
    inputs.dir(rootProject.file("companions/mika/scripts"))
    systemProperty("mika.python", providers.gradleProperty("mikaPython").getOrElse("python3"))
}

// Needs Python 3.10+, not hooked into check; run ./gradlew :core:cliTest explicitly when needed
val cliTest by tasks.registering(Exec::class) {
    group = "verification"
    description = "CLI 进程、假 ADB、独立 Skill 与真实 HTTP 契约测试 (Python 3.10+)"
    dependsOn(cliContractTest)
    workingDir(rootProject.projectDir)
    commandLine(providers.gradleProperty("mikaPython").getOrElse("python3"), "-m", "unittest", "discover", "-s", "companions/mika/tests", "-v")
}
