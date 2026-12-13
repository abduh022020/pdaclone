package com.pdaclone.tether

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors

class ProxyService : Service() {

    companion object {
        const val HTTP_PORT = 8000
        const val SOCKS_PORT = 1080
        const val CHANNEL_ID = "PdaCloneServiceChannel"
        const val ACTION_START_USB = "START_USB"
        const val ACTION_START_WIFIDIRECT = "START_WIFIDIRECT"
        const val ACTION_START_HOTSPOT = "START_HOTSPOT"
        const val ACTION_STOP = "STOP"

        var isRunning = false
        var wifiDirectInfo = "Belum aktif"
        var hotspotIpInfo = "192.168.43.1"
    }

    private var httpServerSocket: ServerSocket? = null
    private var socksServerSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private var wakeLock: PowerManager.WakeLock? = null
    private var p2pManager: WifiP2pManager? = null
    private var p2pChannel: WifiP2pManager.Channel? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PdaClone::TetherLock")
        p2pManager = getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        p2pChannel = p2pManager?.initialize(this, mainLooper, null)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_USB -> {
                startForeground(1, createNotification("USB Tether Aktif (HTTP:$HTTP_PORT | SOCKS5:$SOCKS_PORT)"))
                startServers()
            }
            ACTION_START_WIFIDIRECT -> {
                startForeground(1, createNotification("Wi-Fi Direct Aktif (HTTP:$HTTP_PORT | SOCKS5:$SOCKS_PORT)"))
                startServers()
                startWifiDirectGroup()
            }
            ACTION_START_HOTSPOT -> {
                hotspotIpInfo = getLocalHotspotIp()
                startForeground(1, createNotification("Hotspot Proxy Aktif ($hotspotIpInfo)"))
                startServers()
            }
            ACTION_STOP -> {
                stopTethering()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startServers() {
        if (isRunning) return
        isRunning = true
        wakeLock?.acquire(12 * 60 * 60 * 1000L)

        executor.execute {
            try {
                httpServerSocket = ServerSocket(HTTP_PORT)
                while (isRunning) {
                    val clientSocket = httpServerSocket?.accept() ?: break
                    executor.execute { handleHttpClient(clientSocket) }
                }
            } catch (_: Exception) {}
        }

        executor.execute {
            try {
                socksServerSocket = ServerSocket(SOCKS_PORT)
                while (isRunning) {
                    val clientSocket = socksServerSocket?.accept() ?: break
                    executor.execute { handleSocks5Client(clientSocket) }
                }
            } catch (_: Exception) {}
        }
    }

    private fun handleHttpClient(clientSocket: Socket) {
        try {
            clientSocket.soTimeout = 30000
            val clientIn = clientSocket.getInputStream()
            val clientOut = clientSocket.getOutputStream()
            val reader = BufferedReader(InputStreamReader(clientIn))

            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 3) return

            val method = parts[0]
            val target = parts[1]

            val headers = mutableListOf<String>()
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                if (!line!!.startsWith("Proxy-", ignoreCase = true)) {
                    headers.add(line!!)
                }
            }

            if (method.equals("CONNECT", ignoreCase = true)) {
                val hostPort = target.split(":")
                val host = hostPort[0]
                val port = if (hostPort.size > 1) hostPort[1].toInt() else 443

                val remoteSocket = Socket(host, port)
                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                clientOut.flush()

                val t1 = executor.submit { pipeStreams(clientIn, remoteSocket.getOutputStream()) }
                val t2 = executor.submit { pipeStreams(remoteSocket.getInputStream(), clientOut) }
                t1.get()
                t2.get()
                remoteSocket.close()
            } else {
                val url = URL(target)
                val host = url.host
                val port = if (url.port != -1) url.port else 80
                val path = if (url.file.isEmpty()) "/" else url.file

                val remoteSocket = Socket(host, port)
                val remoteOut = remoteSocket.getOutputStream()

                val forwardReq = StringBuilder("$method $path HTTP/1.1\r\n")
                for (h in headers) {
                    forwardReq.append("$h\r\n")
                }
                forwardReq.append("\r\n")
                remoteOut.write(forwardReq.toString().toByteArray())
                remoteOut.flush()

                pipeStreams(remoteSocket.getInputStream(), clientOut)
                remoteSocket.close()
            }
        } catch (_: Exception) {
        } finally {
            try { clientSocket.close() } catch (_: Exception) {}
        }
    }

    private fun handleSocks5Client(client: Socket) {
        try {
            client.soTimeout = 30000
            val input = client.getInputStream()
            val output = client.getOutputStream()

            val ver = input.read()
            val nMethods = input.read()
            if (ver != 5 || nMethods <= 0) return
            val methods = ByteArray(nMethods)
            input.read(methods)
            output.write(byteArrayOf(0x05, 0x00))
            output.flush()

            val reqHeader = ByteArray(4)
            if (input.read(reqHeader) != 4) return
            val cmd = reqHeader[1].toInt()
            val atyp = reqHeader[3].toInt()

            val targetHost = when (atyp) {
                1 -> {
                    val addr = ByteArray(4)
                    input.read(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: ""
                }
                3 -> {
                    val len = input.read()
                    val domain = ByteArray(len)
                    input.read(domain)
                    String(domain)
                }
                else -> return
            }

            val portBytes = ByteArray(2)
            input.read(portBytes)
            val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

            if (cmd == 1) {
                val remote = Socket(targetHost, targetPort)
                output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()

                val t1 = executor.submit { pipeStreams(input, remote.getOutputStream()) }
                val t2 = executor.submit { pipeStreams(remote.getInputStream(), output) }
                t1.get()
                t2.get()
                remote.close()
            } else if (cmd == 3) {
                val udpRelay = DatagramSocket(0)
                val localPort = udpRelay.localPort
                val localIp = client.localAddress.address

                val reply = ByteArray(4 + localIp.size + 2)
                reply[0] = 0x05
                reply[1] = 0x00
                reply[2] = 0x00
                reply[3] = 0x01
                System.arraycopy(localIp, 0, reply, 4, localIp.size)
                reply[4 + localIp.size] = ((localPort shr 8) and 0xFF).toByte()
                reply[4 + localIp.size + 1] = (localPort and 0xFF).toByte()
                output.write(reply)
                output.flush()

                handleUdpRelay(udpRelay, client)
            }
        } catch (_: Exception) {
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun handleUdpRelay(udpSocket: DatagramSocket, tcpControl: Socket) {
        val buf = ByteArray(65535)
        var clientAddr: InetAddress? = null
        var clientPort = -1

        executor.execute {
            try {
                while (!tcpControl.isClosed && isRunning) {
                    val packet = DatagramPacket(buf, buf.size)
                    udpSocket.receive(packet)

                    if (clientAddr == null || (packet.address == clientAddr && packet.port == clientPort)) {
                        clientAddr = packet.address
                        clientPort = packet.port
                        val data = packet.data
                        if (packet.length < 10) continue
                        val atyp = data[3].toInt()
                        var offset = 4
                        val destIp = when (atyp) {
                            1 -> {
                                val ip = ByteArray(4)
                                System.arraycopy(data, offset, ip, 0, 4)
                                offset += 4
                                InetAddress.getByAddress(ip)
                            }
                            3 -> {
                                val len = data[offset++].toInt() and 0xFF
                                val dom = String(data, offset, len)
                                offset += len
                                InetAddress.getByName(dom)
                            }
                            else -> continue
                        }
                        val destPort = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
                        offset += 2
                        val payloadLen = packet.length - offset
                        val outPacket = DatagramPacket(data, offset, payloadLen, destIp, destPort)
                        udpSocket.send(outPacket)
                    } else if (clientAddr != null) {
                        val srcIp = packet.address.address
                        val header = ByteArray(4 + srcIp.size + 2 + packet.length)
                        header[3] = 0x01
                        System.arraycopy(srcIp, 0, header, 4, srcIp.size)
                        header[4 + srcIp.size] = ((packet.port shr 8) and 0xFF).toByte()
                        header[4 + srcIp.size + 1] = (packet.port and 0xFF).toByte()
                        System.arraycopy(packet.data, 0, header, 4 + srcIp.size + 2, packet.length)
                        udpSocket.send(DatagramPacket(header, header.size, clientAddr, clientPort))
                    }
                }
            } catch (_: Exception) {
            } finally {
                udpSocket.close()
            }
        }
    }

    private fun pipeStreams(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(16384)
        try {
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                output.write(buffer, 0, bytesRead)
                output.flush()
            }
        } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun startWifiDirectGroup() {
        p2pManager?.createGroup(p2pChannel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                p2pManager?.requestGroupInfo(p2pChannel) { group ->
                    if (group != null) {
                        wifiDirectInfo = "SSID: ${group.networkName}\nPass: ${group.passphrase}\nGateway: 192.168.49.1 (HTTP:$HTTP_PORT | SOCKS5:$SOCKS_PORT)"
                    }
                }
            }
            override fun onFailure(reason: Int) {
                wifiDirectInfo = "Gagal membuat Wi-Fi Direct (Kode: $reason)"
            }
        })
    }

    private fun getLocalHotspotIp(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            for (intf in interfaces) {
                if (intf.name.contains("ap", ignoreCase = true) || intf.name.contains("wlan", ignoreCase = true)) {
                    for (addr in intf.inetAddresses) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            return addr.hostAddress ?: "192.168.43.1"
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return "192.168.43.1"
    }

    private fun stopTethering() {
        isRunning = false
        try { httpServerSocket?.close() } catch (_: Exception) {}
        try { socksServerSocket?.close() } catch (_: Exception) {}
        p2pManager?.removeGroup(p2pChannel, null)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wifiDirectInfo = "Nonaktif"
    }

    private fun createNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PdaClone Tethering")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_tether_usb)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "PdaClone Service", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
