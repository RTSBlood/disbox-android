package io.github.rtsblood.disbox.bridge

import io.github.rtsblood.disbox.storage.SaveTarget
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/**
 * Open write streams for one page. The map is confined to the main thread (session scope);
 * blocking I/O runs on [io]. Each stream serializes its writes with a mutex. The shim also
 * waits for every ack before sending the next chunk, which gives natural backpressure.
 */
internal class SaveStreamRegistry(
    private val io: CoroutineDispatcher,
    private val cleanupScope: CoroutineScope,
) {
    private class OpenStream(val target: SaveTarget, val output: OutputStream) {
        val lock = Mutex()
        var closed = false
    }

    private val streams = HashMap<Int, OpenStream>()
    private var nextId = 1

    suspend fun open(target: SaveTarget): Int {
        val output = try {
            withContext(io) { target.openOutput() }
        } catch (_: IOException) {
            withContext(NonCancellable + io) { target.discard() }
            throw BridgeError("NotAllowedError", "The file could not be opened for writing.")
        } catch (_: SecurityException) {
            withContext(NonCancellable + io) { target.discard() }
            throw BridgeError("NotAllowedError", "The file could not be opened for writing.")
        }
        val id = nextId++
        streams[id] = OpenStream(target, output)
        return id
    }

    suspend fun write(id: Int, bytes: ByteArray, offset: Int, length: Int) {
        val stream = streams[id] ?: throw BridgeError.invalidState("The stream is not open.")
        stream.lock.withLock {
            if (stream.closed) throw BridgeError.invalidState("The stream is not open.")
            try {
                withContext(io) { stream.output.write(bytes, offset, length) }
            } catch (_: IOException) {
                streams.remove(id)
                stream.closed = true
                withContext(NonCancellable + io) { closeQuietly(stream.output); stream.target.discard() }
                throw BridgeError.invalidState("Writing to the file failed (storage full or unavailable).")
            }
        }
    }

    suspend fun close(id: Int): SaveTarget {
        val stream = streams.remove(id) ?: throw BridgeError.invalidState("The stream is not open.")
        stream.lock.withLock {
            stream.closed = true
            withContext(NonCancellable + io) {
                try {
                    stream.output.close()
                    stream.target.commit()
                } catch (_: IOException) {
                    stream.target.discard()
                    throw BridgeError.invalidState("The file could not be finalized.")
                }
            }
        }
        return stream.target
    }

    suspend fun abort(id: Int) {
        val stream = streams.remove(id) ?: return
        stream.lock.withLock {
            stream.closed = true
            withContext(NonCancellable + io) {
                closeQuietly(stream.output)
                stream.target.discard()
            }
        }
    }

    /** Called when the page goes away: partial files are deleted, never left half-written. */
    fun abortAll() {
        if (streams.isEmpty()) return
        val abandoned = streams.values.toList()
        streams.clear()
        cleanupScope.launch {
            for (stream in abandoned) {
                stream.lock.withLock {
                    stream.closed = true
                    closeQuietly(stream.output)
                    stream.target.discard()
                }
            }
        }
    }

    private fun closeQuietly(output: OutputStream) {
        try {
            output.close()
        } catch (_: IOException) {
            // Discarding anyway.
        }
    }
}
