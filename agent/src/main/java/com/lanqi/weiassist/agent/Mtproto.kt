package com.lanqi.weiassist.agent

import android.content.Context
import com.lanqi.weiassist.channels.ChannelException
import com.lanqi.weiassist.channels.LargeFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Big files over MTProto, through the libmtproto.so program (module :mtproto). */
class Mtproto(private val context: Context, private val token: String, private val apiId: String, private val apiHash: String) : LargeFiles {
    private val lock = Mutex() // one session file, one process at a time

    override suspend fun download(message: String, dest: File) {
        dest.parentFile?.mkdirs()
        run("down", message, dest.path)
    }

    override suspend fun upload(chat: String, file: File, name: String, mime: String, caption: String) =
        run("up", chat, file.path, name, mime, caption.take(1024))

    private suspend fun run(command: String, vararg args: String) = lock.withLock {
        runInterruptible(Dispatchers.IO) {
            val binary = File(context.applicationInfo.nativeLibraryDir, "libmtproto.so")
            val session = File(context.filesDir, "mtproto-${token.substringBefore(':')}.json")
            val builder = ProcessBuilder(listOf(binary.path, command, session.path) + args).redirectErrorStream(true)
            builder.environment().apply { put("TG_API_ID", apiId); put("TG_API_HASH", apiHash); put("TG_BOT_TOKEN", token) }
            val process = try { builder.start() } catch (e: java.io.IOException) { throw ChannelException("MTProto is not in this build") }
            try {
                val output = process.inputStream.bufferedReader().readText()
                if (process.waitFor() != 0) throw ChannelException("MTProto: " + output.replace(token, "<token>").takeLast(200))
            } catch (e: java.io.IOException) {
                throw ChannelException("MTProto was interrupted")
            } finally {
                process.destroy()
            }
        }
    }
}
