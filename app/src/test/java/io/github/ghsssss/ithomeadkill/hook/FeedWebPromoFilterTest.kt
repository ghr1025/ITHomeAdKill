package io.github.ghsssss.ithomeadkill.hook

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import io.github.ghsssss.ithomeadkill.settings.ModuleSettings
import io.github.ghsssss.ithomeadkill.settings.Toggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

class FeedWebPromoFilterTest {
    private val filter = requireNotNull(FeedWebPromoFilter.forTesting(javaClass.classLoader!!))
    private val defaults = ModuleSettings.defaults("11111111-1111-4111-8111-111111111111")

    @Test fun removesOnlyTheConfirmedCardAndRetainsExactOrderAndMetadata() {
        val ordinary = card(10000, BANNER).also { it.addProperty("story", "normal") }
        val otherWeb = card(10004, "https://img.ithome.com/other/banner.html")
        val localGuide = card(10023, "file:///data/user/0/com.ruanmei.ithome/files/news_html_template/fragment/hongbao.html")
        val response = response(ordinary, card(10004, BANNER), otherWeb, localGuide, card(10004, BANNER))
        val data = response.getAsJsonObject("data")
        val rows = data.getAsJsonArray("list")
        val originalRows = rows.toList()
        val before = response.deepCopy().apply { getAsJsonObject("data").getAsJsonArray("list").remove(4); getAsJsonObject("data").getAsJsonArray("list").remove(1) }

        assertEquals(2, filter.remove(FEED_URL + "?page=2", 200, response, defaults))
        assertEquals(before, response)
        assertSame(data, response.getAsJsonObject("data"))
        assertSame(originalRows[0], rows[0])
        assertSame(originalRows[2], rows[1])
        assertSame(originalRows[3], rows[2])
        assertEquals(0, filter.remove(FEED_URL, 200, response, defaults))
    }

    @Test fun appliesOnlyToSuccessfulHomeFeedsWhenTheWebPromoSettingIsEnabled() {
        val settingsOff = defaults.copy(toggles = defaults.toggles + (Toggle.WEB_PROMOS to false))
        for ((url, status, settings) in listOf(
            Triple(FEED_URL, 200, null),
            Triple(FEED_URL, 200, defaults.copy(toggles = defaults.toggles + (Toggle.MASTER to false))),
            Triple(FEED_URL, 200, settingsOff),
            Triple(FEED_URL, 304, defaults),
            Triple("http://napi.ithome.com/api/topmenu/getfeeds", 200, defaults),
            Triple("https://napi.ithome.com.example.org/api/topmenu/getfeeds", 200, defaults),
            Triple("https://napi.ithome.com:8443/api/topmenu/getfeeds", 200, defaults),
            Triple("https://napi.ithome.com/api/topmenu/getfeeds/other", 200, defaults),
            Triple("https://napi.ithome.com/api/news/indexv2/android/955", 200, defaults),
        )) {
            val response = response(card(10004, BANNER))
            val rows = response.getAsJsonObject("data").getAsJsonArray("list")
            val originalRow = rows[0]
            assertEquals(url, 0, filter.remove(url, status, response, settings))
            assertSame(originalRow, rows[0])
        }

        val otherToggleOff = defaults.copy(toggles = defaults.toggles + (Toggle.AD_CARDS to false))
        val response = response(card(10004, BANNER))
        assertEquals(1, filter.remove(FEED_URL, 200, response, otherToggleOff))
    }

    @Test fun preservesNearMatchesMalformedCardsAndNonArrayData() {
        val response = response(
            card(10000, BANNER), card(10023, BANNER), card(JsonPrimitive("10004"), BANNER),
            card(JsonPrimitive(10004.5), BANNER), card(10004, "$BANNER.bak"),
            card(10004, BANNER.replace("img.ithome.com", "img.ithome.com.example.org")),
            card(10004, "${BANNER}.bak?next=https://img.ithome.com/zuihuimai/static/s11/2026-zfb/banner.html"),
            card(10004, "file:///data/user/0/com.ruanmei.ithome/files/news_html_template/fragment/hongbao.html"),
            card(10004, BANNER.replace("banner.html", "banner1.png")),
            JsonNull.INSTANCE,
            JsonObject(),
        )
        val list = response.getAsJsonObject("data").getAsJsonArray("list")
        val original = list.toList()
        assertEquals(0, filter.remove(FEED_URL, 200, response, defaults))
        assertEquals(original.size, list.size())
        original.forEachIndexed { index, value -> assertSame(value, list[index]) }

        val wrongList = response(card(10004, BANNER))
        wrongList.getAsJsonObject("data").add("list", JsonObject())
        val badRows = wrongList.getAsJsonObject("data").get("list")
        assertEquals(0, filter.remove(FEED_URL, 200, wrongList, defaults))
        assertSame(badRows, wrongList.getAsJsonObject("data").get("list"))
    }

    @Test fun rejectsWrongBodyOrUnsuccessfulJsonWithoutReplacingIt() {
        for (invalid in listOf(
            null,
            JsonParser.parseString("[]"),
            JsonParser.parseString("{\"success\":false,\"data\":{\"list\":[]}}"),
            JsonParser.parseString("{\"success\":true,\"data\":null}"),
            response(card(10004, BANNER)).apply { addProperty("success", "true") },
        )) {
            assertEquals(0, filter.remove(FEED_URL, 200, invalid, defaults))
        }
        val noSuccess = JsonObject().apply { add("data", JsonObject().apply { add("list", JsonArray().apply { add(card(10004, BANNER)) }) }) }
        val rows = noSuccess.getAsJsonObject("data").getAsJsonArray("list")
        val ad = rows[0]
        assertEquals(0, filter.remove(FEED_URL, 200, noSuccess, defaults))
        assertSame(ad, rows[0])

        val normal = response(card(10004, BANNER))
        assertEquals(0, filter.remove(FEED_URL, 200, JsonPrimitive("not an object"), defaults))
        assertNotNull(normal.getAsJsonObject("data").getAsJsonArray("list")[0])
    }

    private fun response(vararg rows: JsonElement): JsonObject = JsonObject().apply {
        addProperty("success", true)
        add("traceId", JsonNull.INSTANCE)
        add("data", JsonObject().apply {
            addProperty("stamp", "opaque")
            addProperty("hasMore", true)
            addProperty("hideFooter", false)
            add("list", JsonArray().apply { rows.forEach(::add) })
        })
    }

    private fun card(type: Int, url: String) = card(JsonPrimitive(type), url)
    private fun card(type: JsonElement, url: String) = JsonObject().apply {
        add("feedType", type)
        add("feedContent", JsonObject().apply {
            addProperty("url", url)
            addProperty("title", "支付宝活动报道")
        })
    }

    private companion object {
        const val FEED_URL = "https://napi.ithome.com/api/topmenu/getfeeds"
        const val BANNER = "https://img.ithome.com/zuihuimai/static/s11/2026-zfb/banner.html"
    }
}
