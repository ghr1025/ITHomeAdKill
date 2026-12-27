package io.github.ghsssss.ithomeadkill.hook

import io.github.ghsssss.ithomeadkill.settings.ModuleSettings
import io.github.ghsssss.ithomeadkill.settings.Toggle
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URI
import java.net.URL
import java.util.WeakHashMap

/** Removes one confirmed ad from Retrofit's Gson tree before the feed callback sees it. */
internal class FeedWebPromoFilter private constructor(
    private val gson: GsonApi,
    private val envelopeClass: Class<*>?,
    private val responseClass: Class<*>?,
) {
    private data class Binding(
        val response: Field,
        val payload: Field,
        val status: Field,
        val request: Field,
        val url: Field,
    )

    private val bindings = WeakHashMap<Class<*>, Binding>()

    @Synchronized
    fun remove(result: Any?, settings: ModuleSettings?): Int = safely {
        val envelope = envelopeClass ?: return@safely 0
        if (result == null || result.javaClass !== envelope) return@safely 0
        val binding = bindings[envelope] ?: bindingFor(envelope)?.also { bindings[envelope] = it }
            ?: return@safely 0
        val response = binding.response.get(result) ?: return@safely 0
        val request = binding.request.get(response) ?: return@safely 0
        val url = binding.url.get(request)?.toString() ?: return@safely 0
        val status = binding.status.getInt(response)
        remove(url, status, binding.payload.get(result), settings)
    } ?: 0

    /** Returns the number removed. All declines and reflection errors preserve the original tree. */
    fun remove(url: String, status: Int, body: Any?, settings: ModuleSettings?): Int = safely {
        if (status != 200 || !isHomeFeed(url) || body == null || !gson.objectClass.isInstance(body) ||
            settings?.enabled(Toggle.WEB_PROMOS) != true) return@safely 0
        if (gson.asObject.invoke(body).let { gson.get.invoke(it, "success") }
                .let { it == null || !gson.elementClass.isInstance(it) || gson.asPrimitiveOrNull(it)?.let { p ->
                    gson.isBoolean.invoke(p) == true && gson.boolean.invoke(p) == true
                } != true }) return@safely 0

        val root = gson.asObject.invoke(body)
        val data = gson.getObject.invoke(root, "data") ?: return@safely 0
        val rows = gson.getArray.invoke(data, "list") ?: return@safely 0
        val removals = mutableListOf<Int>()
        for (index in (gson.arraySize.invoke(rows) as Int) - 1 downTo 0) {
            val row = gson.arrayGet.invoke(rows, index) ?: continue
            if (!gson.objectClass.isInstance(row)) continue
            val type = gson.get.invoke(row, "feedType") ?: continue
            val primitiveType = gson.asPrimitiveOrNull(type) ?: continue
            if (gson.isNumber.invoke(primitiveType) != true || gson.string.invoke(primitiveType) != "10004") continue
            val content = gson.getObject.invoke(row, "feedContent") ?: continue
            val target = gson.get.invoke(content, "url") ?: continue
            val primitiveTarget = gson.asPrimitiveOrNull(target) ?: continue
            if (gson.isString.invoke(primitiveTarget) != true) continue
            if (!CardRules.isAlipayBanner(gson.string.invoke(primitiveTarget) as String)) continue
            removals += index
        }
        for (index in removals) gson.arrayRemove.invoke(rows, index)
        removals.size
    } ?: 0

    private fun isHomeFeed(url: String): Boolean = runCatching {
        val endpoint = URI(url)
        endpoint.scheme == "https" && endpoint.rawAuthority == "napi.ithome.com" &&
            endpoint.rawPath == "/api/topmenu/getfeeds"
    }.getOrDefault(false)

    private fun bindingFor(type: Class<*>): Binding? = safely {
        val envelope = envelopeClass ?: return@safely null
        val httpResponse = responseClass ?: return@safely null
        if (type !== envelope) return@safely null
        val top = fields(type)
        val response = top.singleOrNull { it.type === httpResponse } ?: return@safely null
        val payload = top.singleOrNull { it.type === Any::class.java } ?: return@safely null
        val transportFields = fields(httpResponse)
        val request = transportFields.singleOrNull { field ->
            field.type.name.startsWith("okhttp3.") && fields(field.type).let { members ->
                members.any { it.type === String::class.java } && members.any { Map::class.java.isAssignableFrom(it.type) }
            }
        } ?: return@safely null
        val url = fields(request.type).singleOrNull { field ->
            field.type.name.startsWith("okhttp3.") && methods(field.type).any { method ->
                !Modifier.isStatic(method.modifiers) && method.parameterCount == 0 &&
                    (method.returnType === URI::class.java || method.returnType === URL::class.java)
            }
        } ?: return@safely null
        val status = transportFields.singleOrNull { it.type === Int::class.javaPrimitiveType } ?: return@safely null
        listOf(response, payload, status, request, url).forEach { it.isAccessible = true }
        Binding(response, payload, status, request, url)
    }

    companion object {
        private const val RETROFIT_PACKAGE = "retrofit2."
        private const val OKHTTP_PACKAGE = "okhttp3."
        private const val PARSER_CLASS = "retrofit2.w"
        private const val PARSER_METHOD = "d"
        private const val RESPONSE_CLASS = "retrofit2.g0"
        private const val HTTP_RESPONSE_CLASS = "okhttp3.f0"

        fun resolve(loader: ClassLoader): FeedWebPromoFilter? = safely {
            val gson = GsonApi.resolve(loader) ?: return@safely null
            val envelope = Class.forName(RESPONSE_CLASS, false, loader)
            val response = Class.forName(HTTP_RESPONSE_CLASS, false, loader)
            val parser = Class.forName(PARSER_CLASS, false, loader)
            val method = parser.getDeclaredMethod(PARSER_METHOD, response)
            if (method.returnType !== envelope || Modifier.isStatic(method.modifiers)) return@safely null
            FeedWebPromoFilter(gson, envelope, response)
        }

        fun parser(loader: ClassLoader): Method? = safely {
            val envelope = Class.forName(RESPONSE_CLASS, false, loader)
            val response = Class.forName(HTTP_RESPONSE_CLASS, false, loader)
            val parser = Class.forName(PARSER_CLASS, false, loader)
            parser.getDeclaredMethod(PARSER_METHOD, response).takeIf {
                it.returnType === envelope && !Modifier.isStatic(it.modifiers)
            }
        }

        internal fun forTesting(loader: ClassLoader): FeedWebPromoFilter? = safely {
            val gson = GsonApi.resolve(loader) ?: return@safely null
            FeedWebPromoFilter(gson, null, null)
        }

        private fun fields(type: Class<*>): List<Field> = runCatching {
            type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        }.getOrDefault(emptyList())

        private fun methods(type: Class<*>): List<Method> = runCatching { type.declaredMethods.toList() }
            .getOrDefault(emptyList())

        private inline fun <T> safely(block: () -> T): T? = runCatching(block).getOrNull()
    }

    private data class GsonApi(
        val elementClass: Class<*>,
        val objectClass: Class<*>,
        val arrayClass: Class<*>,
        private val primitiveClass: Class<*>,
        val asObject: Method,
        val get: Method,
        val getObject: Method,
        val getArray: Method,
        val asPrimitive: Method,
        val isBoolean: Method,
        val boolean: Method,
        val isNumber: Method,
        val isString: Method,
        val string: Method,
        val arraySize: Method,
        val arrayGet: Method,
        val arrayRemove: Method,
    ) {
        fun asPrimitiveOrNull(value: Any): Any? = if (elementClass.isInstance(value) &&
            isJsonPrimitive.invoke(value) == true) asPrimitive.invoke(value) else null

        private val isJsonPrimitive: Method = elementClass.getMethod("isJsonPrimitive")

        companion object {
            fun resolve(loader: ClassLoader): GsonApi? = runCatching {
                val element = Class.forName("com.google.gson.JsonElement", false, loader)
                val obj = Class.forName("com.google.gson.JsonObject", false, loader)
                val array = Class.forName("com.google.gson.JsonArray", false, loader)
                val primitive = Class.forName("com.google.gson.JsonPrimitive", false, loader)
                GsonApi(
                    element, obj, array, primitive,
                    element.getMethod("getAsJsonObject"), obj.getMethod("get", String::class.java),
                    obj.getMethod("getAsJsonObject", String::class.java),
                    obj.getMethod("getAsJsonArray", String::class.java),
                    element.getMethod("getAsJsonPrimitive"), primitive.getMethod("isBoolean"),
                    primitive.getMethod("getAsBoolean"), primitive.getMethod("isNumber"),
                    primitive.getMethod("isString"), primitive.getMethod("getAsString"),
                    array.getMethod("size"), array.getMethod("get", Int::class.javaPrimitiveType!!),
                    array.getMethod("remove", Int::class.javaPrimitiveType!!),
                )
            }.getOrNull()
        }
    }
}
