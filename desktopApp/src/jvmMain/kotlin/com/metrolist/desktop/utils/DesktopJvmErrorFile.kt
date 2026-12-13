package com.metrolist.desktop.utils

import com.metrolist.shared.utils.XdgUtils
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.system.exitProcess

private const val JVM_ERROR_FILE_RELAUNCH = "METROLIST_JVM_ERROR_FILE_RELAUNCH"

internal fun configureDesktopJvmErrorFile() {
    if (System.getProperty("jpackage.app-path").isNullOrBlank() && System.getenv("APPIMAGE").isNullOrBlank()) return
    runCatching {
        val directory = File(XdgUtils.getXdgStateHome(), "metrolist/logs")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create JVM crash log directory: $directory" }
        val pattern = jvmErrorFilePattern(directory)
        val runtime = ManagementFactory.getRuntimeMXBean()
        val configured = runtime.inputArguments.lastOrNull { it.startsWith("-XX:ErrorFile=") }?.substringAfter('=')
        if (matchesJvmErrorFile(directory, configured)) return
        check(!matchesJvmErrorFile(directory, System.getenv(JVM_ERROR_FILE_RELAUNCH))) {
            "The launcher did not apply the JVM error file override"
        }

        ProcessBuilder(desktopRestartCommand())
            .prepareDesktopRelaunch()
            .withJvmErrorFile(directory)
            .apply { environment()[JVM_ERROR_FILE_RELAUNCH] = pattern }
            .inheritIO()
            .start()
        if (System.getenv("METROLIST_STARTUP_TRACE") == "1") {
            println("[Startup] stage=jvm-error-file-relaunch pid=${ProcessHandle.current().pid()} uptimeMs=${runtime.uptime}")
        }
        exitProcess(0)
    }.onFailure { System.err.println("Unable to configure JVM crash log: ${it.message}") }
}

internal fun jvmErrorFilePattern(directory: File): String = directory.absolutePath.replace("%", "%%") + File.separator + "hs_err_pid%p.log"

internal fun matchesJvmErrorFile(directory: File, configured: String?): Boolean =
    configured != null &&
        runCatching {
            File(configured).toPath().toAbsolutePath().normalize() ==
                File(jvmErrorFilePattern(directory)).toPath().normalize()
        }.getOrDefault(false)

internal fun ProcessBuilder.withJvmErrorFile(directory: File): ProcessBuilder =
    apply {
        val option = "-XX:ErrorFile=${jvmErrorFilePattern(directory)}"
        val quotedOption = "\"${option.replace("\"", "\"'\"'\"")}\""
        environment()["_JAVA_OPTIONS"] = listOfNotNull(environment()["_JAVA_OPTIONS"], quotedOption).joinToString(" ")
    }
