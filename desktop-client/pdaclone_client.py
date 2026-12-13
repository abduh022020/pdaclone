import os
import platform
import re
import subprocess
import time

PROXY_HOST = "127.0.0.1"
PROXY_PORT = "8000"
OS_TYPE = platform.system()


def run_cmd(cmd):
    return subprocess.run(
        cmd, shell=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True
    )


def set_system_proxy(enable=True, host=PROXY_HOST, port=PROXY_PORT):
    if OS_TYPE == "Linux":
        if enable:
            run_cmd("gsettings set org.gnome.system.proxy mode 'manual'")
            run_cmd(f"gsettings set org.gnome.system.proxy.http host '{host}'")
            run_cmd(f"gsettings set org.gnome.system.proxy.http port {port}")
            run_cmd(f"gsettings set org.gnome.system.proxy.https host '{host}'")
            run_cmd(f"gsettings set org.gnome.system.proxy.https port {port}")
        else:
            run_cmd("gsettings set org.gnome.system.proxy mode 'none'")
    elif OS_TYPE == "Windows":
        reg_path = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings"
        if enable:
            run_cmd(f'reg add "{reg_path}" /v ProxyEnable /t REG_DWORD /d 1 /f')
            run_cmd(
                f'reg add "{reg_path}" /v ProxyServer /t REG_SZ /d "{host}:{port}" /f'
            )
        else:
            run_cmd(f'reg add "{reg_path}" /v ProxyEnable /t REG_DWORD /d 0 /f')


def spoof_ttl(enable=True):
    if OS_TYPE == "Linux":
        val = "65" if enable else "64"
        os.system(f"sudo sysctl -w net.ipv4.ip_default_ttl={val} > /dev/null 2>&1")
    elif OS_TYPE == "Windows":
        val = "65" if enable else "128"
        os.system(f"netsh int ipv4 set glob defaultcurhoplimit={val} > nul 2>&1")


def check_adb_device():
    res = run_cmd("adb devices")
    lines = [
        line.strip()
        for line in res.stdout.splitlines()
        if "\tdevice" in line
    ]
    return len(lines) > 0


def get_default_gateway():
    if OS_TYPE == "Linux":
        res = run_cmd("ip route show default")
        match = re.search(r"default via (\d+\.\d+\.\d+\.\d+)", res.stdout)
        if match:
            return match.group(1)
    elif OS_TYPE == "Windows":
        res = run_cmd("route print 0.0.0.0")
        match = re.search(r"0\.0\.0\.0\s+0\.0\.0\.0\s+(\d+\.\d+\.\d+\.\d+)", res.stdout)
        if match:
            return match.group(1)
    return None


def usb_mode():
    print("[*] Menunggu perangkat Android terhubung via USB (Pastikan USB Debugging aktif)...")
    connected = False
    try:
        while True:
            has_device = check_adb_device()
            if has_device and not connected:
                print("[+] HP terdeteksi! Mengaktifkan ADB port forwarding...")
                run_cmd(f"adb forward tcp:{PROXY_PORT} tcp:{PROXY_PORT}")
                set_system_proxy(True, "127.0.0.1", PROXY_PORT)
                spoof_ttl(True)
                connected = True
                print(f"[✓] TERSAMBUNG! Internet aktif via USB ({PROXY_HOST}:{PROXY_PORT}).")
                print("    Tekan Ctrl+C untuk memutuskan dan mereset proxy.")
            elif not has_device and connected:
                print("[-] Koneksi USB terputus! Mereset proxy sistem...")
                set_system_proxy(False)
                connected = False
            time.sleep(2)
    except KeyboardInterrupt:
        print("\n[*] Memutuskan koneksi dan membersihkan pengaturan...")
        run_cmd("adb forward --remove-all")
        set_system_proxy(False)
        spoof_ttl(False)
        print("[✓] Selesai.")


def wifi_direct_mode():
    gateway_ip = "192.168.49.1"
    print("[*] Pastikan laptop sudah terhubung ke Wi-Fi Direct dari HP Android.")
    print(f"[*] Mengatur System Proxy ke {gateway_ip}:{PROXY_PORT}...")
    set_system_proxy(True, gateway_ip, PROXY_PORT)
    spoof_ttl(True)
    print("[✓] TERSAMBUNG! Tekan Ctrl+C untuk mematikan.")
    try:
        while True:
            time.sleep(1)
    except KeyboardInterrupt:
        print("\n[*] Mereset proxy sistem...")
        set_system_proxy(False)
        spoof_ttl(False)
        print("[✓] Selesai.")


def hotspot_mode():
    print("[*] Mencari koneksi Wi-Fi Hotspot dari HP...")
    gateway_ip = get_default_gateway()
    if not gateway_ip:
        print("[!] Gagal mendeteksi Gateway Wi-Fi. Pastikan laptop sudah tersambung ke Hotspot HP.")
        gateway_ip = input("Masukkan IP Proxy HP secara manual (contoh 192.168.43.1): ").strip()

    print(f"[+] Gateway Hotspot terdeteksi: {gateway_ip}")
    set_system_proxy(True, gateway_ip, PROXY_PORT)
    spoof_ttl(True)
    print(f"[✓] TERSAMBUNG! Menggunakan Hotspot Proxy ({gateway_ip}:{PROXY_PORT}) + TTL 65.")
    print("    Tekan Ctrl+C untuk memutuskan dan mereset proxy.")
    try:
        while True:
            time.sleep(1)
    except KeyboardInterrupt:
        print("\n[*] Mereset proxy sistem...")
        set_system_proxy(False)
        spoof_ttl(False)
        print("[✓] Selesai.")


if __name__ == "__main__":
    print("=== PdaClone Desktop Connector (HTTP System Proxy) ===")
    print("1. Mode USB Tether (Otomatis via ADB)")
    print("2. Mode Wi-Fi Direct (Gateway 192.168.49.1)")
    print("3. Mode Hotspot Biasa (Auto-Detect Gateway)")
    pilihan = input("Pilih mode (1/2/3): ").strip()

    if pilihan == "1":
        usb_mode()
    elif pilihan == "2":
        wifi_direct_mode()
    elif pilihan == "3":
        hotspot_mode()
    else:
        print("Pilihan tidak valid.")
