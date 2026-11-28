package com.rakib.linux.vnc

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Minimal RFB (Remote Framebuffer) client — just enough to view and
 * control the local TigerVNC server (localhost:5901) that Rakib Linux
 * starts inside proot.
 *
 * - Protocol 3.8, security type None (server is started with
 *   `-SecurityTypes None -localhost yes`, loopback only)
 * - 32bpp true-colour pixel format, encodings: Raw (0), CopyRect (1),
 *   DesktopSize (-223)
 * - Pointer + key events, incremental framebuffer updates
 *
 * No password / DES is implemented on purpose: the VNC server never
 * leaves the phone (loopback), and adding VNC auth would only add a
 * false sense of security. If a future version binds VNC to the LAN,
 * VNC authentication must be added first.
 */
class RfbClient(
    private val host: String = "127.0.0.1",
    private val port: Int = 5901
) {
    companion object {
        private const val TAG = "RfbClient"
        private const val ENC_RAW = 0
        private const val ENC_COPY_RECT = 1
        private const val ENC_DESKTOP_SIZE = -223
    }

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null

    @Volatile var width: Int = 0
        private set
    @Volatile var height: Int = 0
        private set
    @Volatile var desktopName: String = ""
        private set

    private val pixelsLock = Any()
    private var pixels: IntArray = IntArray(0)
    private var bitmap: Bitmap? = null

    private val _frameVersion = MutableStateFlow(0L)
    /** Bumped on every framebuffer update — the view redraws from it. */
    val frameVersion: StateFlow<Long> = _frameVersion.asStateFlow()

    private val running = AtomicBoolean(false)
    private var readThread: Thread? = null

    val isConnected: Boolean get() = socket?.isConnected == true && running.get()

    /** Snapshot the current framebuffer into [out] (must be width*height).
     *  Returns false when no frame has arrived yet. */
    fun copyPixels(out: IntArray): Boolean {
        synchronized(pixelsLock) {
            if (pixels.isEmpty() || out.size < pixels.size) return false
            pixels.copyInto(out)
            return true
        }
    }

    fun connect() {
        val s = Socket(host, port)
        socket = s
        input = DataInputStream(s.getInputStream())
        output = DataOutputStream(s.getOutputStream())
        val inp = input!!

        // 1. Protocol version: "RFB 003.008\n"
        val version = ByteArray(12)
        inp.readFully(version)
        output!!.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
        output!!.flush()

        // 2. Security types: [count, types...] — expect None (1).
        val count = inp.readUnsignedByte()
        val types = ByteArray(count)
        inp.readFully(types)
        if (!types.contains(1.toByte())) {
            throw IllegalStateException("VNC server requires authentication (no None security type) — start it with -SecurityTypes None")
        }
        output!!.writeByte(1) // choose None
        output!!.flush()

        // 3. SecurityResult (4 bytes) must be 0.
        val secResult = inp.readInt()
        if (secResult != 0) throw IllegalStateException("VNC security handshake failed: $secResult")

        // 4. ClientInit: shared = 1.
        output!!.writeByte(1)
        output!!.flush()

        // 5. ServerInit.
        width = inp.readUnsignedShort()
        height = inp.readUnsignedShort()
        inp.skipBytes(16) // pixel format (we set our own below)
        val nameLen = inp.readInt()
        val nameBytes = ByteArray(nameLen)
        inp.readFully(nameBytes)
        desktopName = String(nameBytes, Charsets.UTF_8)
        Log.i(TAG, "connected: ${width}x$height name=$desktopName")

        synchronized(pixelsLock) {
            pixels = IntArray(width * height)
            bitmap?.recycle()
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }

        // 6. SetPixelFormat: 32bpp, depth 24, little-endian, true colour,
        //    red max 255 shift 16, green max 255 shift 8, blue max 255 shift 0.
        val out = output!!
        out.writeByte(0) // SetPixelFormat
        out.writeByte(0); out.writeByte(0); out.writeByte(0) // padding
        out.writeByte(32) // bitsPerPixel
        out.writeByte(24) // depth
        out.writeByte(0)  // bigEndian
        out.writeByte(1)  // trueColour
        out.writeShort(255) // redMax
        out.writeShort(255) // greenMax
        out.writeShort(255) // blueMax
        out.writeByte(16) // redShift
        out.writeByte(8)  // greenShift
        out.writeByte(0)  // blueShift
        out.writeByte(0); out.writeByte(0); out.writeByte(0) // padding
        // 7. SetEncodings: Raw, CopyRect, DesktopSize.
        out.writeByte(2) // SetEncodings
        out.writeByte(0) // padding
        out.writeShort(3) // count
        out.writeInt(ENC_RAW)
        out.writeInt(ENC_COPY_RECT)
        out.writeInt(ENC_DESKTOP_SIZE)
        out.flush()

        // 8. Full framebuffer request, then start the read loop.
        requestUpdate(incremental = false)
        running.set(true)
        readThread = thread(name = "rfb-read", isDaemon = true) { readLoop() }
    }

    fun disconnect() {
        running.set(false)
        try { socket?.close() } catch (_: Exception) {}
        readThread?.interrupt()
    }

    /** Ask the server for an update (incremental after the first full one). */
    @Synchronized
    fun requestUpdate(incremental: Boolean) {
        val out = output ?: return
        try {
            out.writeByte(3) // FramebufferUpdateRequest
            out.writeByte(if (incremental) 1 else 0)
            out.writeShort(0) // x
            out.writeShort(0) // y
            out.writeShort(width)
            out.writeShort(height)
            out.flush()
        } catch (e: Exception) {
            Log.w(TAG, "requestUpdate failed", e)
        }
    }

    @Synchronized
    fun sendPointer(x: Int, y: Int, buttonMask: Int) {
        val out = output ?: return
        try {
            out.writeByte(5) // PointerEvent
            out.writeByte(buttonMask)
            out.writeShort(x)
            out.writeShort(y)
            out.flush()
        } catch (e: Exception) {
            Log.w(TAG, "sendPointer failed", e)
        }
    }

    @Synchronized
    fun sendKey(keysym: Int, down: Boolean) {
        val out = output ?: return
        try {
            out.writeByte(4) // KeyEvent
            out.writeByte(if (down) 1 else 0)
            out.writeByte(0); out.writeByte(0) // padding
            out.writeInt(keysym)
            out.flush()
        } catch (e: Exception) {
            Log.w(TAG, "sendKey failed", e)
        }
    }

    /** Type one character (printable ASCII / Latin-1 maps 1:1 to keysym). */
    fun sendChar(c: Char) {
        val keysym = when (c) {
            '\n' -> 0xFF0D
            '\t' -> 0xFF09
            else -> c.code
        }
        sendKey(keysym, true)
        sendKey(keysym, false)
    }

    fun sendBackspace() {
        sendKey(0xFF08, true); sendKey(0xFF08, false)
    }

    fun sendEnter() {
        sendKey(0xFF0D, true); sendKey(0xFF0D, false)
    }

    private fun readLoop() {
        val inp = input ?: return
        try {
            while (running.get()) {
                val type = inp.readUnsignedByte()
                when (type) {
                    0 -> readFramebufferUpdate(inp)
                    1 -> { // SetColourMapEntries — not used (true colour)
                        inp.skipBytes(1 + 2)
                        val n = inp.readUnsignedShort()
                        inp.skipBytes(n * 6)
                    }
                    2 -> { /* Bell — ignore */ }
                    3 -> { // ServerCutText
                        inp.skipBytes(3)
                        val len = inp.readInt()
                        inp.skipBytes(len)
                    }
                    else -> {
                        Log.w(TAG, "unknown server message type: $type — disconnecting")
                        break
                    }
                }
            }
        } catch (e: EOFException) {
            Log.i(TAG, "VNC connection closed by server")
        } catch (e: Exception) {
            if (running.get()) Log.w(TAG, "readLoop error", e)
        } finally {
            running.set(false)
        }
    }

    private fun readFramebufferUpdate(inp: DataInputStream) {
        inp.skipBytes(1) // padding
        val rects = inp.readUnsignedShort()
        var changed = false
        for (i in 0 until rects) {
            val x = inp.readUnsignedShort()
            val y = inp.readUnsignedShort()
            val w = inp.readUnsignedShort()
            val h = inp.readUnsignedShort()
            val encoding = inp.readInt()
            when (encoding) {
                ENC_RAW -> {
                    val count = w * h
                    val buf = ByteArray(count * 4)
                    inp.readFully(buf)
                    synchronized(pixelsLock) {
                        var p = 0
                        for (row in 0 until h) {
                            val destRow = (y + row) * width + x
                            for (col in 0 until w) {
                                val b = buf[p].toInt() and 0xFF
                                val g = buf[p + 1].toInt() and 0xFF
                                val r = buf[p + 2].toInt() and 0xFF
                                pixels[destRow + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                                p += 4
                            }
                        }
                    }
                    changed = true
                }
                ENC_COPY_RECT -> {
                    val srcX = inp.readUnsignedShort()
                    val srcY = inp.readUnsignedShort()
                    synchronized(pixelsLock) {
                        val tmp = IntArray(w * h)
                        for (row in 0 until h) {
                            val src = (srcY + row) * width + srcX
                            System.arraycopy(pixels, src, tmp, row * w, w)
                        }
                        for (row in 0 until h) {
                            System.arraycopy(tmp, row * w, pixels, (y + row) * width + x, w)
                        }
                    }
                    changed = true
                }
                ENC_DESKTOP_SIZE -> {
                    // New size arrives in the rect header itself.
                    synchronized(pixelsLock) {
                        width = w
                        height = h
                        pixels = IntArray(w * h)
                        bitmap?.recycle()
                        bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    }
                    changed = true
                }
                else -> {
                    Log.w(TAG, "unsupported encoding $encoding — disconnecting")
                    running.set(false)
                    return
                }
            }
        }
        if (changed) {
            synchronized(pixelsLock) {
                bitmap?.setPixels(pixels, 0, width, 0, 0, width, height)
            }
            _frameVersion.value = _frameVersion.value + 1
        }
        requestUpdate(incremental = true)
    }

    /** The latest rendered frame (do not mutate). May be null before the
     *  first update. */
    fun currentBitmap(): Bitmap? = synchronized(pixelsLock) { bitmap }
}
