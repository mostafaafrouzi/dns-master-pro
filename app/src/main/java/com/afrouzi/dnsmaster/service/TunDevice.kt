package com.afrouzi.dnsmaster.service

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor

/** Packet-level access to the VPN interface. */
interface TunDevice {
    /** Blocks until a packet is available. Returns its length, or -1 once the device is shut down. */
    fun read(buffer: ByteArray): Int

    fun write(packet: ByteArray)

    /** Unblocks a pending [read]. Safe to call from any thread. */
    fun shutdown()

    /** Releases the interface. Must only be called when no [read] is in progress. */
    fun close()
}

/**
 * [TunDevice] on top of the descriptor returned by VpnService.Builder.establish().
 *
 * That descriptor is non-blocking, so reading it in a loop would spin the CPU. We sleep in poll()
 * instead, together with a pipe that lets [shutdown] wake the reader up reliably.
 */
class ParcelTunDevice(private val tun: ParcelFileDescriptor) : TunDevice {

    private val wakeRead: FileDescriptor
    private val wakeWrite: FileDescriptor
    private val lock = Any()
    private var closed = false

    init {
        val pipe = Os.pipe()
        wakeRead = pipe[0]
        wakeWrite = pipe[1]
    }

    override fun read(buffer: ByteArray): Int {
        val tunPoll = StructPollfd().apply {
            fd = tun.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        val wakePoll = StructPollfd().apply {
            fd = wakeRead
            events = OsConstants.POLLIN.toShort()
        }
        val fds = arrayOf(tunPoll, wakePoll)

        while (true) {
            try {
                Os.poll(fds, -1)
                if (wakePoll.revents.toInt() != 0) return -1

                val events = tunPoll.revents.toInt()
                if (events and OsConstants.POLLIN != 0) {
                    val length = Os.read(tun.fileDescriptor, buffer, 0, buffer.size)
                    return if (length > 0) length else -1
                }
                // POLLERR / POLLHUP / POLLNVAL: the interface is gone
                if (events != 0) return -1
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EINTR && e.errno != OsConstants.EAGAIN) return -1
            }
        }
    }

    override fun write(packet: ByteArray) {
        synchronized(lock) {
            if (closed) return
            Os.write(tun.fileDescriptor, packet, 0, packet.size)
        }
    }

    override fun shutdown() {
        synchronized(lock) {
            if (closed) return
            try {
                Os.write(wakeWrite, byteArrayOf(1), 0, 1)
            } catch (ignored: Exception) {}
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try { tun.close() } catch (ignored: Exception) {}
            try { Os.close(wakeRead) } catch (ignored: Exception) {}
            try { Os.close(wakeWrite) } catch (ignored: Exception) {}
        }
    }
}
