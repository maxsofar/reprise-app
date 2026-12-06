package dev.player.tv.data

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * Reads smb:// addresses for the player, from anywhere in the file (seeking is a new read
 * position, not a new stream). Reads go out a megabyte at a time: one network round trip each,
 * where ExoPlayer's own small reads would make thousands.
 */
@OptIn(UnstableApi::class)
class SmbDataSource : BaseDataSource(/* isNetwork = */ true) {
    private var file: com.hierynomus.smbj.share.File? = null
    private var uri: Uri? = null
    private var opened = false
    private var position = 0L
    private var remaining = 0L
    private val buffer = ByteArray(CHUNK)
    private var bufferStart = 0L
    private var bufferLength = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val address = SmbAddress.parse(dataSpec.uri.toString())
            ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        val f = try {
            SmbPool.open(address)
        } catch (e: Exception) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        file = f
        val size = f.fileInformation.standardInformation.endOfFile
        if (dataSpec.position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        position = dataSpec.position
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - position
        bufferLength = 0
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        if (position < bufferStart || position >= bufferStart + bufferLength) fill()
        if (bufferLength == 0) return C.RESULT_END_OF_INPUT
        val from = (position - bufferStart).toInt()
        val n = minOf(length.toLong(), (bufferLength - from).toLong(), remaining).toInt()
        System.arraycopy(buffer, from, target, offset, n)
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    private fun fill() {
        val f = file ?: throw IOException("Closed")
        val want = minOf(CHUNK.toLong(), remaining).toInt()
        var got = 0
        try {
            while (got < want) {
                val n = f.read(buffer, position + got, got, want - got)
                if (n <= 0) break
                got += n
            }
        } catch (e: Exception) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        bufferStart = position
        bufferLength = got
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        runCatching { file?.close() }
        file = null
        bufferLength = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = SmbDataSource()
    }

    private companion object {
        const val CHUNK = 1 shl 20
    }
}
