package com.sculta.android

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

data class ScultaBuildResult(
    val success: Boolean,
    val exitCode: Int,
    val log: String,
    val glbFile: File?,
    val previewPngFile: File?,
    val durationMs: Long
)

object ScultaRunner {

    suspend fun build(
        context: Context,
        sourceCode: String,
        strict: Boolean,
        outputBaseName: String = "model"
    ): ScultaBuildResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val binary = File(context.applicationInfo.nativeLibraryDir, "libsculta_cli.so")

        if (!binary.exists()) {
            return@withContext ScultaBuildResult(
                success = false,
                exitCode = -1,
                log = "Sculta engine binary not found at: ${binary.absolutePath}",
                glbFile = null,
                previewPngFile = null,
                durationMs = System.currentTimeMillis() - start
            )
        }

        val workDir = File(context.cacheDir, "sculta_work").apply { mkdirs() }
        val safeName = outputBaseName
            .substringBeforeLast(".")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "model" }

        val inputFile = File(workDir, "$safeName.sculta")
        val glbFile = File(workDir, "$safeName.glb")
        val pngFile = File(workDir, "$safeName.png")

        glbFile.delete()
        pngFile.delete()
        inputFile.writeText(sourceCode, Charsets.UTF_8)

                val command = listOf(
            binary.absolutePath,
            "eval",
            if (strict) "--strict" else "--no-strict",
            "--scene",
            "--out", glbFile.absolutePath,
            "--render", pngFile.absolutePath,
            inputFile.absolutePath
        )


        try {
            val process = ProcessBuilder(command)
                .directory(workDir)
                .redirectErrorStream(true)
                .start()

            val output = process.inputStream.bufferedReader().use { it.readText() }
            val finished = process.waitFor(45, TimeUnit.SECONDS)

            if (!finished) {
                process.destroyForcibly()
                return@withContext ScultaBuildResult(
                    success = false,
                    exitCode = -2,
                    log = "Build timed out after 45 seconds.\n$output",
                    glbFile = null,
                    previewPngFile = null,
                    durationMs = System.currentTimeMillis() - start
                )
            }

            val exitCode = process.exitValue()
            val durationMs = System.currentTimeMillis() - start
            val hasGlb = glbFile.exists() && glbFile.length() > 0L
            val hasPng = pngFile.exists() && pngFile.length() > 0L

            val hint = if (exitCode == 3 && strict) {
                "\n\nTip: Exit code 3 means a boolean required an approximate shift " +
                    "(SCULTA_BOOLEAN_APPROXIMATE). Toggle 'Strict' off to inspect the result."
            } else {
                ""
            }

            ScultaBuildResult(
                success = exitCode == 0 && hasGlb,
                exitCode = exitCode,
                log = (output.ifBlank { if (exitCode == 0) "Build succeeded." else "Build failed (exit code $exitCode)." }) + hint,
                glbFile = if (hasGlb) glbFile else null,
                previewPngFile = if (hasPng) pngFile else null,
                durationMs = durationMs
            )
        } catch (e: Exception) {
            ScultaBuildResult(
                success = false,
                exitCode = -3,
                log = "Execution error: ${e.message}",
                glbFile = null,
                previewPngFile = null,
                durationMs = System.currentTimeMillis() - start
            )
        }
    }
}
