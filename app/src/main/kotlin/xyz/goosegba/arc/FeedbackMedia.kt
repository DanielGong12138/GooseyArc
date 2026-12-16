// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

/** Only copies a user-picked media stream. No directory traversal, file paths, logcat or gallery access. */
internal object FeedbackMedia {
    fun pick(context: Context, uri: Uri, dir: File, remaining: Long): File {
        require(uri.scheme == "content")
        val resolver=context.contentResolver
        val type=resolver.getType(uri)
        require(type in setOf("image/jpeg","image/png","image/webp","video/mp4"))
        dir.mkdirs()
        val input=File.createTempFile("pick-",".tmp",dir)
        try {
            requireNotNull(resolver.openInputStream(uri)).use { src ->
                input.outputStream().use { dst ->
                    val buf=ByteArray(65536)
                    var total=0
                    while(true) {
                        val n=src.read(buf)
                        if(n<0)break
                        total+=n
                        require(total<=24*1024*1024)
                        dst.write(buf,0,n)
                    }
                }
            }
            return prepare(input, type=="video/mp4",dir,remaining)
        } finally { input.delete() }
    }

    fun prepare(input: File, video: Boolean, dir: File, remaining: Long): File {
        val output=File(dir,"clip-"+UUID.randomUUID()+if(video) ".mp4" else ".jpg")
        try {
            if(video) stripVideo(input,output,remaining) else {
                val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                BitmapFactory.decodeFile(input.path,opts)
                require(opts.outMimeType in setOf("image/jpeg","image/png","image/webp"))
                require(opts.outWidth in 1..16384 && opts.outHeight in 1..16384)
                opts.inJustDecodeBounds=false
                opts.inSampleSize=1
                while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize > 2048) opts.inSampleSize*=2
                val image=requireNotNull(BitmapFactory.decodeFile(input.path,opts))
                try {
                    output.outputStream().use { require(image.compress(Bitmap.CompressFormat.JPEG,90,it)) }
                } finally { image.recycle() }
            }
            require(output.length() in 1..minOf(remaining,FeedbackPolicy.maxMedia.toLong()))
            return output
        } catch (e:Exception) { output.delete(); throw e }
    }

    private fun stripVideo(input: File, output: File, remaining: Long) {
        val src=MediaExtractor()
        try {
            src.setDataSource(input.path)
            val index=(0 until src.trackCount).single {
                src.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true
            }
            val format=src.getTrackFormat(index)
            val mime=requireNotNull(format.getString(MediaFormat.KEY_MIME))
            require(mime=="video/avc" || mime=="video/hevc")
            val w=format.getInteger(MediaFormat.KEY_WIDTH)
            val h=format.getInteger(MediaFormat.KEY_HEIGHT)
            require(w in 1..8192 && h in 1..8192 && w.toLong()*h<=16_000_000)
            val clean=MediaFormat.createVideoFormat(mime,w,h)
            for (key in listOf("csd-0","csd-1","csd-2")) format.getByteBuffer(key)?.let { clean.setByteBuffer(key,it) }
            val mux=MediaMuxer(output.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                if(format.containsKey(MediaFormat.KEY_ROTATION)) {
                    val angle=format.getInteger(MediaFormat.KEY_ROTATION)
                    if(angle in listOf(0,90,180,270)) mux.setOrientationHint(angle)
                }
                val track=mux.addTrack(clean)
                mux.start()
                src.selectTrack(index)
                val bytes=ByteBuffer.allocateDirect(FeedbackPolicy.maxMedia)
                var count=0
                var total=0L
                val info=MediaCodec.BufferInfo()
                val start=src.sampleTime
                while(src.sampleTrackIndex==index) {
                    bytes.clear()
                    val n=src.readSampleData(bytes,0)
                    require(n>0 && n<=bytes.capacity() && src.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED==0)
                    total+=n
                    require(total<=remaining && ++count<=7200 && src.sampleTime-start in 0..120_000_000L)
                    val sync=src.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    info.set(0,n,src.sampleTime-start,if(sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(track,bytes,info)
                    if (!src.advance()) break
                }
                require(count>0)
                mux.stop()
            } finally { mux.release() }
        } finally { src.release() }
    }
}