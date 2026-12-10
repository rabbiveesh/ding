package app.ding.data

import app.ding.core.ChangeStore
import app.ding.core.StoreException
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The change log on this phone: one file per key in [dir]. Each write goes to a temporary
 * file first and is then moved into place, so a crash never leaves half a change behind.
 */
class FileChangeStore(private val dir: File) : ChangeStore {
    override fun put(key: String, value: ByteArray) = guarded {
        dir.mkdirs()
        val tmp = File.createTempFile("put", ".tmp", dir)
        tmp.writeBytes(value)
        Files.move(tmp.toPath(), fileFor(key).toPath(), StandardCopyOption.ATOMIC_MOVE)
        Unit
    }

    override fun valuesUnder(prefix: String): List<ByteArray> = guarded {
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && !it.name.endsWith(".tmp") }
            .filter { keyOf(it).startsWith(prefix) }
            .sortedBy { it.name }
            .map { it.readBytes() }
    }

    override fun keysUnder(prefix: String): List<String> = guarded {
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && !it.name.endsWith(".tmp") }
            .map(::keyOf)
            .filter { it.startsWith(prefix) }
            .sorted()
    }

    override fun get(key: String): ByteArray? = guarded {
        fileFor(key).takeIf { it.isFile }?.readBytes()
    }

    override fun remove(key: String) = guarded {
        Files.deleteIfExists(fileFor(key).toPath())
        Unit
    }

    /** The file the entry under [key] is kept in (there or not). */
    fun fileFor(key: String) = File(dir, URLEncoder.encode(key, Charsets.UTF_8.name()))

    private fun keyOf(file: File) = URLDecoder.decode(file.name, Charsets.UTF_8.name())

    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw StoreException.Failed(e.message ?: e.javaClass.simpleName)
    }
}
