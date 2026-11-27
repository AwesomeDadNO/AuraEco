package no.aura.compat

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompatTest {
    private fun h(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun jsonBehavesLikeOrgJson() {
        val o = JSONObject("""{"a":1,"b":"x","c":[1,{"d":true}],"e":null,"f":2.5,"g":12345678901,"h":"7"}""")
        assertEquals(1, o.optInt("a")); assertEquals("1", o.optString("a")); assertEquals("x", o.optString("b"))
        assertEquals("", o.optString("e")); assertEquals("", o.optString("missing")); assertEquals("z", o.optString("missing", "z"))
        assertEquals(2.5, o.optDouble("f")); assertEquals(2, o.optInt("f")); assertEquals(12345678901L, o.optLong("g")); assertEquals(7, o.optInt("h"))
        assertTrue(o.optJSONArray("c")!!.optJSONObject(1)!!.optBoolean("d")); assertNull(o.optJSONObject("b"))
        assertTrue(o.isNull("e")); assertTrue(o.has("e"))
        assertFailsWith<JSONException> { o.getString("missing") }
        assertFailsWith<JSONException> { JSONObject("{bad") }
        val back = JSONObject(o.toString()); assertEquals(o.toString(), back.toString())
        assertEquals(""""q\"\\\n"""", JSONObject.quote("q\"\\\n"))
        val built = JSONObject().put("n", 3).put("s", "å").put("l", listOf(1, "2")).put("m", mapOf("k" to null)).put("gone", null)
        assertEquals("""{"n":3,"s":"å","l":[1,"2"],"m":{}}""", built.toString())
        assertEquals("ü€", JSONObject("""{"u":"\u00fc\u20ac"}""").getString("u"))
    }

    @Test fun sha256AndHmac() {
        assertContentEquals(h("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"), Sha256.hash(ByteArray(0)))
        assertContentEquals(h("f9d10c4507e4f8b26049504b0ceed4c43b1dfcb4ce4e6a6a298fb47736dc25a3"), Sha256.hash("hello aura".encodeToByteArray()))
        assertContentEquals(h("8955cf19dabf1333d75ee2b8c4b4e392533fee341d069a54b8241b19827ebd52"), Sha256.hmac(ByteArray(32) { it.toByte() }, "hello aura".encodeToByteArray()))
        val long = ByteArray(1000) { (it * 7).toByte() }
        assertEquals(32, Sha256.hash(long).size)
    }

    @Test fun urlCoding() {
        assertEquals("a+b%26c%3D%C3%A5*-._", URLEncoder.encode("a b&c=å*-._", "UTF-8"))
        assertEquals("a b&c=å", URLDecoder.decode("a+b%26c%3D%C3%A5", "UTF-8"))
        assertEquals("aGk", Base64.getUrlEncoder().withoutPadding().encodeToString("hi".encodeToByteArray()))
        assertContentEquals("hi".encodeToByteArray(), Base64.getDecoder().decode("aGk"))
        assertContentEquals("hi".encodeToByteArray(), Base64.getDecoder().decode("aGk="))
    }

    @Test fun uri() {
        val u = URI("http://user@192.168.1.5:8096/emby/x?y=1#f")
        assertEquals("http", u.scheme); assertEquals("192.168.1.5", u.host); assertEquals(8096, u.port)
        assertEquals("user", u.rawUserInfo); assertEquals("y=1", u.rawQuery); assertEquals("f", u.rawFragment); assertEquals("/emby/x", u.rawPath)
        assertEquals(-1, URI("https://plex.tv/api").port)
        val base = URI("http://h:1/a/b/")
        assertEquals("http://h:1/a/b/c.jpg", base.resolve("c.jpg").toString())
        assertEquals("http://h:1/x.jpg", base.resolve("/x.jpg").toString())
        assertEquals("http://h:1/a/x.jpg", base.resolve("../x.jpg").toString())
        assertEquals("https://other/x", base.resolve("https://other/x").toString())
        assertEquals("[::1]", URI("http://[::1]:80/").host)
    }

    @Test fun oneDecimal() { assertEquals("1.5", 1.46.oneDecimal()); assertEquals("12.0", 12.0.oneDecimal()) }
}
