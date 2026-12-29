package it.smartphonecombo.uecapabilityparser.server

import io.javalin.http.HttpStatus
import io.javalin.testtools.HttpClient
import io.javalin.testtools.JavalinTest
import io.mockk.every
import io.mockk.mockkStatic
import it.smartphonecombo.uecapabilityparser.extension.custom
import it.smartphonecombo.uecapabilityparser.extension.toInputSource
import it.smartphonecombo.uecapabilityparser.io.Custom
import it.smartphonecombo.uecapabilityparser.io.IOUtils
import it.smartphonecombo.uecapabilityparser.model.LogType
import it.smartphonecombo.uecapabilityparser.model.index.LibraryIndex
import it.smartphonecombo.uecapabilityparser.model.index.LibraryIndexImmutable
import it.smartphonecombo.uecapabilityparser.model.index.MultiIndexLine
import it.smartphonecombo.uecapabilityparser.util.Config
import it.smartphonecombo.uecapabilityparser.util.MultiParsing
import java.io.File
import java.net.http.HttpRequest.BodyPublishers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

internal class ServerModeEditTest {
    @TempDir lateinit var store: File

    @AfterEach fun teardown() = Config.clear()

    @Test
    fun disabledWithoutToken() {
        val item = upload(false)
        test(null) { client ->
            Assertions.assertFalse("/store/delete" in client.get("/status").body.string())
            Assertions.assertEquals(HttpStatus.NOT_FOUND.code, client.edit("delete", item.id))
        }
    }

    @Test
    fun wrongToken() {
        val item = upload(false)
        test("secret") { client ->
            for (token in listOf(null, "", "Secret", "secret2")) {
                val code = client.edit("delete", item.id, token = token)
                Assertions.assertEquals(HttpStatus.UNAUTHORIZED.code, code)
            }
            Assertions.assertEquals(2, client.list().items.size)
        }
    }

    @Test fun setDescription() = testDescription(false)

    @Test fun setDescriptionCompressed() = testDescription(true)

    private fun testDescription(compression: Boolean) {
        val multi = upload(compression)
        val itemId = multi.indexLineIds.first()
        test("secret") { client ->
            for (id in listOf(multi.id, itemId)) {
                val code = client.edit("setDescription", id, ""","description":"New $id"""")
                Assertions.assertEquals(HttpStatus.OK.code, code)
            }
        }
        // After a restart it's read from the files
        test("secret") { client ->
            val index = client.list()
            Assertions.assertEquals("New ${multi.id}", index.multiItems.single().description)
            val item = index.items.single { it.id == itemId }
            Assertions.assertEquals("New $itemId", item.description)
            Assertions.assertEquals(1, item.inputs.size)
            Assertions.assertEquals(compression, item.compressed)
        }
    }

    @Test
    fun deleteItems() {
        val multi = upload(false)
        test("secret") { client ->
            val (first, second) = multi.indexLineIds

            Assertions.assertEquals(HttpStatus.OK.code, client.edit("delete", first))
            Assertions.assertEquals(listOf(second), client.list().items.map { it.id })
            Assertions.assertEquals(
                listOf(second),
                client.list().multiItems.single().indexLineIds,
            )
            Assertions.assertEquals(HttpStatus.NOT_FOUND.code, client.edit("delete", first))

            Assertions.assertEquals(HttpStatus.OK.code, client.edit("delete", second))
            Assertions.assertTrue(client.list().multiItems.isEmpty())
        }
        test("secret") { client -> Assertions.assertTrue(client.list().items.isEmpty()) }
        Assertions.assertEquals(5, File(store, "trash").walk().count(File::isFile))
    }

    @Test
    fun deleteMultiItem() {
        val multi = upload(true)
        val reparsingLines =
            multi.indexLineIds.joinToString("") {
                """{"id":"$it","timestamp":0,"parserVersion":"test"}""" + "\n"
            }
        File(store, "reparsing.json").writeText(reparsingLines)
        test("secret") { client ->
            Assertions.assertEquals(HttpStatus.OK.code, client.edit("delete", multi.id))
        }
        test("secret") { client -> Assertions.assertTrue(client.list().items.isEmpty()) }
        Assertions.assertTrue(File(store, "reparsing.json").readText().isBlank())
        // two outputs, two inputs and one multi item
        Assertions.assertEquals(5, File(store, "trash").walk().count(File::isFile))
    }

    @Test
    fun invalidId() {
        upload(false)
        test("secret") { client ->
            val code = client.edit("delete", "../input")
            Assertions.assertEquals(HttpStatus.BAD_REQUEST.code, code)
        }
    }

    /** Store a multi item with two items */
    private fun upload(compression: Boolean): MultiIndexLine {
        listOf("input", "output", "multi").forEach { IOUtils.createDirectories("$store/$it") }
        val input = File("src/test/resources/pcap/input/0xB826MixedRfPm.pcap").toInputSource()
        return MultiParsing(listOf(listOf(input)), listOf(LogType.P), emptyList())
            .store(LibraryIndex(0), store.path, compression)
    }

    private fun test(token: String?, action: (HttpClient) -> Unit) {
        Config["store"] = store.path
        Config["adminToken"] = token.orEmpty()
        JavalinTest.test(JavalinApp().newServer()) { _, client ->
            dispatcher.scheduler.advanceUntilIdle()
            action(client)
        }
    }

    private fun HttpClient.edit(
        action: String,
        id: String,
        fields: String = "",
        token: String? = "secret",
    ): Int =
        request("/store/$action") {
                it.post(BodyPublishers.ofString("""{"id":"$id"$fields}"""))
                if (token != null) it.header("Authorization", "Bearer $token")
            }
            .code

    private fun HttpClient.list(): LibraryIndexImmutable =
        Json.custom().decodeFromString(get("/store/list").body.string())

    companion object {
        private val dispatcher = StandardTestDispatcher()

        @JvmStatic
        @BeforeAll
        fun mockDispatchers() {
            mockkStatic(Dispatchers::Custom)
            every { Dispatchers.Custom } returns dispatcher
        }
    }
}
