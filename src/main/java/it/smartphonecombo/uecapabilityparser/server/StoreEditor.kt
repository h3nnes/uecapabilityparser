package it.smartphonecombo.uecapabilityparser.server

import it.smartphonecombo.uecapabilityparser.extension.custom
import it.smartphonecombo.uecapabilityparser.io.IOUtils
import it.smartphonecombo.uecapabilityparser.model.index.IndexLine
import it.smartphonecombo.uecapabilityparser.model.index.LibraryIndex
import it.smartphonecombo.uecapabilityparser.model.index.MultiIndexLine
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json

/** Edits the items of the [store]. The files are changed before the [index] */
class StoreEditor(private val store: String, private val index: LibraryIndex, token: String) {
    private val expectedHeader = "Bearer $token".toByteArray()

    /** Compare the Authorization [header] in constant time */
    fun isAuthorized(header: String?): Boolean =
        header != null && MessageDigest.isEqual(expectedHeader, header.toByteArray())

    /** Return false if [id] doesn't exist */
    @Synchronized
    fun setDescription(id: String, description: String): Boolean {
        val multiLine = index.findMulti(id)
        if (multiLine != null) {
            writeMultiLine(multiLine.copy(description = description))
            return true
        }

        val line = index.find(id) ?: return false
        val old = index.getOutput(id, store) ?: return false
        // A copy, because the cached one can be in use
        val capabilities = old.copy(metadata = old.metadata.toMutableMap())
        // these fields aren't in the constructor
        capabilities.id = old.id
        capabilities.parserVersion = old.parserVersion
        capabilities.timestamp = old.timestamp
        capabilities.setMetadata("description", description)

        val json = Json.custom().encodeToString(capabilities)
        IOUtils.outputFile(json.toByteArray(), "$store/output/$id.json", line.compressed)
        index.putLine(line.copy(description = description))
        return true
    }

    /**
     * Move an item to the trash folder, for a multi item also the items that are only in it. Return
     * false if [id] doesn't exist
     */
    @Synchronized
    fun delete(id: String): Boolean {
        val multiLine = index.findMulti(id)
        if (multiLine != null) {
            val usedElsewhere =
                index.getMultiIndexes().filter { it.id != id }.flatMap { it.indexLineIds }.toSet()
            moveToTrash("multi", "$id.json", multiLine.compressed)
            index.removeMultiLine(id)
            multiLine.indexLineIds
                .filter { it !in usedElsewhere }
                .mapNotNull(index::find)
                .forEach(::deleteItem)
            index.reparsingIndex.store("$store/reparsing.json")
            return true
        }

        val line = index.find(id) ?: return false
        for (multi in index.getMultiIndexes().filter { id in it.indexLineIds }) {
            val leftIds = multi.indexLineIds - id
            if (leftIds.isEmpty()) {
                moveToTrash("multi", "${multi.id}.json", multi.compressed)
                index.removeMultiLine(multi.id)
            } else {
                writeMultiLine(multi.copy(indexLineIds = leftIds))
            }
        }
        deleteItem(line)
        index.reparsingIndex.store("$store/reparsing.json")
        return true
    }

    private fun deleteItem(line: IndexLine) {
        // The output is the first one: without it, the inputs left by an error are ignored
        moveToTrash("output", "${line.id}.json", line.compressed)
        index.removeLine(line.id)
        index.reparsingIndex.remove(line.id)
        line.inputs.forEach { moveToTrash("input", it, line.compressed) }
    }

    private fun writeMultiLine(line: MultiIndexLine) {
        val json = Json.custom().encodeToString(line)
        IOUtils.outputFile(json.toByteArray(), "$store/multi/${line.id}.json", line.compressed)
        index.putMultiLine(line)
    }

    private fun moveToTrash(dir: String, name: String, compressed: Boolean) {
        File("$store/trash/$dir").mkdirs()
        IOUtils.move("$store/$dir/$name", "$store/trash/$dir/$name", compressed)
    }
}
