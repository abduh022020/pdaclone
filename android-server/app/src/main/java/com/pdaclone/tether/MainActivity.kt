package com.pdaclone.tether

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 100)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        val statusText = TextView(this).apply {
            text = "Status: Siap Dihubungkan"
            textSize = 16f
            setPadding(0, 0, 0, 32)
        }

        val btnUsb = Button(this).apply {
            text = "1. Aktifkan USB Tether (HTTP:8000 | SOCKS5:1080)"
            setOnClickListener {
                val intent = Intent(this@MainActivity, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_START_USB
                }
                startForegroundService(intent)
                statusText.text = "Status: USB Tether Aktif\nJalankan pdaclone_client.py atau pdaclone_tun.py di PC."
            }
        }

        val btnWifiDirect = Button(this).apply {
            text = "2. Aktifkan Wi-Fi Direct Hotspot"
            setOnClickListener {
                val intent = Intent(this@MainActivity, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_START_WIFIDIRECT
                }
                startForegroundService(intent)
                layout.postDelayed({
                    statusText.text = "Status: Wi-Fi Direct Aktif\n${ProxyService.wifiDirectInfo}"
                }, 1500)
            }
        }

        val btnHotspot = Button(this).apply {
            text = "3. Aktifkan Mode Hotspot Biasa"
            setOnClickListener {
                val intent = Intent(this@MainActivity, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_START_HOTSPOT
                }
                startForegroundService(intent)
                layout.postDelayed({
                    statusText.text = "Status: Hotspot Proxy Aktif\n1. Nyalakan Hotspot HP\n2. Hubungkan Wi-Fi PC\n3. IP Proxy: ${ProxyService.hotspotIpInfo} (HTTP:8000 | SOCKS5:1080)"
                }, 500)
            }
        }

        val btnStop = Button(this).apply {
            text = "Matikan Semua Koneksi"
            setOnClickListener {
                val intent = Intent(this@MainActivity, ProxyService::class.java).apply {
                    action = ProxyService.ACTION_STOP
                }
                startService(intent)
                statusText.text = "Status: Terputus"
            }
        }

        layout.addView(statusText)
        layout.addView(btnUsb)
        layout.addView(btnWifiDirect)
        layout.addView(btnHotspot)
        layout.addView(btnStop)
        setContentView(layout)
    }
}
