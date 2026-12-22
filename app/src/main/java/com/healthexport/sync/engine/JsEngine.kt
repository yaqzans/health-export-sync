package com.healthexport.sync.engine

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.FunctionBinding
import kotlinx.coroutines.Dispatchers
import java.io.Closeable

/**
 * Runs the sheet's own summary code (Code.gs) on the phone, inside QuickJS.
 * [source] is engine/sheet-mock.js + Code.gs + engine/phone.js joined (see EngineSource).
 * Each call passes one JSON string in (read by the script through hesInput()) and gets one JSON string back.
 * Not thread safe: one sync uses one engine, then closes it.
 */
class JsEngine private constructor(private val js: QuickJs) : Closeable {
    private var input: String = ""

    suspend fun call(function: String, arg: String = ""): String {
        input = arg
        try {
            return js.evaluate<String>("$function()", "call.js", false)
        } finally {
            input = ""
        }
    }

    override fun close() {
        js.close()
    }

    companion object {
        /** Memory cap for the script: a year of data is well under this; a runaway script fails instead of the phone. */
        const val MEMORY_LIMIT_BYTES = 768L * 1024 * 1024

        suspend fun create(source: String): JsEngine {
            val js = QuickJs.create(Dispatchers.Default)
            js.memoryLimit = MEMORY_LIMIT_BYTES
            js.maxStackSize = 4L * 1024 * 1024
            val engine = JsEngine(js)
            js.defineBinding("hesInput", object : FunctionBinding<String> {
                override fun invoke(args: Array<Any?>): String = engine.input
            })
            try {
                js.evaluate<Any?>(source, "engine.js", false)
            } catch (e: Throwable) {
                js.close()
                throw e
            }
            return engine
        }

        fun joinSources(sheetMock: String, codeGs: String, phone: String): String =
            listOf(sheetMock, codeGs, phone).joinToString("\n;\n")
    }
}
