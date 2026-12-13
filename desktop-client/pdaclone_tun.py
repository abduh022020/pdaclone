import os
import platform
import re
import subprocess
import sys
import time

SOCKS_PORT = "1080"
TUN_DEV = "tun0"
TUN_IP = "198.18.0.1"
TUN_GW = "198.18.0.2"
OS_TYPE = platform.system()


def run_cmd(cmd):
    return subprocess.run(
        cmd, shell=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True
    )


def get_orig_gateway():
    if OS_TYPE == "Linux":
        res = run_cmd("ip route show default")
        match = re.search(r"default via (\d+\.\d+\.\d+\.\d+) dev (\S+)", res.stdout)
        if match:
            return match.group(1), match.group(2)
    elif OS_TYPE == "Windows":
        res = run_cmd("route print 0.0.0.0")
        match = re.search(
            r"0\.0\.0\.0\s+0\.0\.0\.0\s+(\d+\.\d+\.\d+\.\d+)\s+(\d+\.\d+\.\d+\.\d+)",
            res.stdout,
        )
        if match:
            return match.group(1), match.group(2)
    return None, None


def spoof_ttl(enable=True):
    if OS_TYPE == "Linux":
        val = "65" if enable else "64"
        run_cmd(f"sysctl -w net.ipv4.ip_default_ttl={val}")
    elif OS_TYPE == "Windows":
        val = "65" if enable else "128"
        run_cmd(f"netsh int ipv4 set glob defaultcurhoplimit={val}")


def start_full_vpn(mode):
    orig_gw, orig_iface = get_orig_gateway()
    tun_proc = None

    if mode == "usb":
        print("[*] Mengaktifkan ADB port forwarding SOCKS5...")
        run_cmd(f"adb forward tcp:{SOCKS_PORT} tcp:{SOCKS_PORT}")
        proxy_ip = "127.0.0.1"
    elif mode == "wifidirect":
        proxy_ip = "192.168.49.1"
    elif mode == "hotspot":
        proxy_ip = orig_gw
        if not proxy_ip:
            print("[!] Gateway Wi-Fi tidak ditemukan.")
            return

    print(f"[+] Target SOCKS5 Server: {proxy_ip}:{SOCKS_PORT}")
    spoof_ttl(True)

    try:
        if OS_TYPE == "Linux":
            run_cmd(f"ip tuntap add mode tun dev {TUN_DEV}")
            run_cmd(f"ip addr add {TUN_IP}/24 dev {TUN_DEV}")
            run_cmd(f"ip link set dev {TUN_DEV} up")

            tun_bin = "./tun2socks" if os.path.exists("./tun2socks") else "tun2socks"
            tun_proc = subprocess.Popen(
                [tun_bin, "-device", TUN_DEV, "-proxy", f"socks5://{proxy_ip}:{SOCKS_PORT}"]
            )
            time.sleep(1.5)

            if proxy_ip != "127.0.0.1" and orig_gw and orig_iface:
                run_cmd(f"ip route add {proxy_ip}/32 via {orig_gw} dev {orig_iface}")

            run_cmd(f"ip route add 0.0.0.0/1 via {TUN_GW} dev {TUN_DEV}")
            run_cmd(f"ip route add 128.0.0.0/1 via {TUN_GW} dev {TUN_DEV}")

            run_cmd("cp /etc/resolv.conf /etc/resolv.conf.pdaclone.bak")
            with open("/etc/resolv.conf", "w") as f:
                f.write("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")

        elif OS_TYPE == "Windows":
            tun_bin = "tun2socks.exe"
            tun_proc = subprocess.Popen(
                [tun_bin, "-device", "wintun", "-proxy", f"socks5://{proxy_ip}:{SOCKS_PORT}"]
            )
            time.sleep(2)

            run_cmd(f'netsh interface ip set address "wintun" static {TUN_IP} 255.255.255.0')
            if proxy_ip != "127.0.0.1" and orig_gw:
                run_cmd(f"route add {proxy_ip} mask 255.255.255.255 {orig_gw} metric 1")
            run_cmd(f"route add 0.0.0.0 mask 128.0.0.0 {TUN_GW} metric 5")
            run_cmd(f"route add 128.0.0.0 mask 128.0.0.0 {TUN_GW} metric 5")
            run_cmd('netsh interface ip set dns "wintun" static 1.1.1.1')

        print("\n[✓] FULL SYSTEM VPN AKTIF!")
        print("    Semua aplikasi, browser, terminal, dan game UDP sekarang lewat HP Android.")
        print("    Tekan Ctrl+C untuk mematikan dan memulihkan jaringan asli...")

        while True:
            time.sleep(1)

    except KeyboardInterrupt:
        print("\n[*] Memulihkan tabel routing dan membersihkan interface...")
    finally:
        if tun_proc:
            tun_proc.terminate()
        if OS_TYPE == "Linux":
            run_cmd(f"ip route del 0.0.0.0/1 via {TUN_GW} dev {TUN_DEV}")
            run_cmd(f"ip route del 128.0.0.0/1 via {TUN_GW} dev {TUN_DEV}")
            if proxy_ip != "127.0.0.1" and orig_gw:
                run_cmd(f"ip route del {proxy_ip}/32")
            run_cmd(f"ip link delete {TUN_DEV}")
            if os.path.exists("/etc/resolv.conf.pdaclone.bak"):
                run_cmd("mv /etc/resolv.conf.pdaclone.bak /etc/resolv.conf")
        elif OS_TYPE == "Windows":
            run_cmd(f"route delete 0.0.0.0 mask 128.0.0.0 {TUN_GW}")
            run_cmd(f"route delete 128.0.0.0 mask 128.0.0.0 {TUN_GW}")
            if proxy_ip != "127.0.0.1":
                run_cmd(f"route delete {proxy_ip}")

        run_cmd("adb forward --remove-all")
        spoof_ttl(False)
        print("[✓] Jaringan kembali normal.")


if __name__ == "__main__":
    if OS_TYPE == "Linux" and os.geteuid() != 0:
        print("[!] Jalankan skrip ini dengan sudo: sudo python3 pdaclone_tun.py")
        sys.exit(1)

    print("=== PdaClone Full-System TUN VPN ===")
    print("1. Mode USB Tether (ADB + SOCKS5)")
    print("2. Mode Wi-Fi Direct (192.168.49.1)")
    print("3. Mode Hotspot Biasa (Auto-Detect Gateway)")
    pilihan = input("Pilih mode (1/2/3): ").strip()

    mode_map = {"1": "usb", "2": "wifidirect", "3": "hotspot"}
    if pilihan in mode_map:
        start_full_vpn(mode_map[pilihan])
    else:
        print("Pilihan tidak valid.")
