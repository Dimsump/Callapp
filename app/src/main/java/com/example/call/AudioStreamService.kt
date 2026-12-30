package com.example.call

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import java.net.SocketTimeoutException

class AudioStreamService : Service() {

    private var senderThread: Thread? = null
    private var receiverThread: Thread? = null
    private var controlReceiverThread: Thread? = null
    private var running = false

    private var senderSocket: DatagramSocket? = null
    private var receiverSocket: DatagramSocket? = null
    private var controlSocket: DatagramSocket? = null
    
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val peerIp = intent?.getStringExtra("peer_ip") ?: return START_NOT_STICKY
        val autoStopMs = intent?.getLongExtra("auto_stop_ms", 0L) ?: 0L
        val listenOnly = intent?.getBooleanExtra("listen_only", false) ?: false
        
        stopCurrentStreaming()
        
        startStreaming(peerIp, listenOnly)
        
        if (autoStopMs > 0) {
            thread {
                try {
                    Thread.sleep(autoStopMs)
                } catch (_: InterruptedException) { }
                if (running) stopSelf()
            }
        }
        return START_STICKY
    }

    private fun stopCurrentStreaming() {
        Log.i("AudioStreamService", "Stopping all streaming components...")
        running = false
        
        // 1. Close sockets to break blocking calls (receive, send)
        try {
            senderSocket?.close()
            receiverSocket?.close()
            controlSocket?.close()
        } catch (e: Exception) {
            Log.e("AudioStreamService", "Error closing sockets", e)
        }
        
        // 2. Stop and release audio hardware immediately
        try {
            audioRecord?.let {
                it.stop()
                it.release()
                Log.i("AudioStreamService", "AudioRecord released")
            }
            audioTrack?.let {
                it.stop()
                it.release()
                Log.i("AudioStreamService", "AudioTrack released")
            }
        } catch (e: Exception) {
            Log.e("AudioStreamService", "Error releasing audio hardware", e)
        }
        audioRecord = null
        audioTrack = null
        
        // 3. Interrupt threads
        senderThread?.interrupt()
        receiverThread?.interrupt()
        controlReceiverThread?.interrupt()
        
        senderSocket = null
        receiverSocket = null
        controlSocket = null
        
        Log.i("AudioStreamService", "Streaming stopped.")
    }

    private fun startStreaming(peerIp: String, listenOnly: Boolean = false) {
        running = true
        if (!listenOnly) {
            // Send call start notification
            thread {
                try {
                    DatagramSocket().use { socket ->
                        val addr = InetAddress.getByName(peerIp)
                        val message = "CALL_START".toByteArray()
                        val pkt = DatagramPacket(message, message.size, addr, 50006)
                        socket.send(pkt)
                        Log.i("AudioStreamService", "Sent CALL_START to $peerIp")
                    }
                } catch (e: Exception) {
                    Log.e("AudioStreamService", "Failed to send CALL_START", e)
                }
            }
        }

        val sampleRate = 8000
        val bufSize = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w("AudioStreamService", "Missing RECORD_AUDIO permission; aborting streaming")
            stopSelf()
            return
        }

        if (!listenOnly) {
            senderThread = thread(name = "AudioSender") {
                try {
                    val record = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
                    audioRecord = record
                    val socket = DatagramSocket()
                    senderSocket = socket
                    val addr = InetAddress.getByName(peerIp)
                    val buffer = ByteArray(bufSize)
                    record.startRecording()
                    Log.i("AudioStreamService", "Sender started")
                    while (running && !socket.isClosed) {
                        val read = record.read(buffer, 0, buffer.size)
                        if (read > 0 && running) {
                            val pkt = DatagramPacket(buffer, read, addr, 50005)
                            socket.send(pkt)
                        }
                    }
                    Log.i("AudioStreamService", "Sender thread exiting")
                } catch (e: Exception) {
                    if (running) Log.e("AudioStreamService", "Exception in sender thread", e)
                } finally {
                    try {
                        audioRecord?.stop()
                        audioRecord?.release()
                    } catch (_: Exception) {}
                    audioRecord = null
                }
            }
        }

        receiverThread = thread(name = "AudioReceiver") {
            try {
                // Ensure the port is free before binding
                val socket = DatagramSocket(50005)
                // Allow receive to timeout periodically to check the `running` flag
                try { socket.soTimeout = 2000 } catch (_: Exception) {}
                receiverSocket = socket
                val trackBufSize = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val track = AudioTrack.Builder().setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                ).setBufferSizeInBytes(trackBufSize).build()
                track.play()
                val buf = ByteArray(2048)
                Log.i("AudioStreamService", "Receiver started on port 50005")
                while (running && !socket.isClosed) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        track.write(packet.data, 0, packet.length)
                    } catch (se: SocketTimeoutException) {
                        // expected when socket.soTimeout expires — loop to re-check `running`
                        continue
                    } catch (se: SocketException) {
                        // Socket closed during shutdown — exit quietly
                        if (running) {
                            Log.e("AudioStreamService", "SocketException in receiver thread", se)
                        }
                        break
                    }
                }
                try { track.stop(); track.release() } catch (_: Exception) {}
                try { socket.close() } catch (_: Exception) {}
            } catch (e: Exception) {
                if (running) Log.e("AudioStreamService", "Exception in receiver thread", e)
            }
        }

        controlReceiverThread = thread(name = "AudioControl") {
            try {
                val socket = DatagramSocket(50006)
                try { socket.soTimeout = 2000 } catch (_: Exception) {}
                controlSocket = socket
                val buf = ByteArray(256)
                Log.i("AudioStreamService", "Control receiver started on port 50006")
                while (running && !socket.isClosed) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val message = String(packet.data, 0, packet.length)
                        if (message == "CALL_START") {
                            Log.i("AudioStreamService", "Received CALL_START from ${packet.address.hostAddress}")
                        }
                    } catch (se: SocketTimeoutException) {
                        continue
                    } catch (se: SocketException) {
                        if (running) Log.e("AudioStreamService", "SocketException in control receiver thread", se)
                        break
                    }
                }
                try { socket.close() } catch (_: Exception) {}
            } catch (e: Exception) {
                if (running) Log.e("AudioStreamService", "Exception in control receiver thread", e)
            }
        }
    }

    override fun onDestroy() {
        stopCurrentStreaming()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
