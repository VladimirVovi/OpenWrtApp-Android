# OpenWrtApp

🌐 **Language:** [Русский](README.md) | **English**

<div align="center">

[![ANDROID | DOWNLOAD APK](https://img.shields.io/badge/ANDROID-DOWNLOAD%20APK-2ea44f?style=for-the-badge&logo=android&logoColor=white)](https://github.com/VladimirVovi/OpenWrtApp-Android/releases/latest)

[![Release](https://img.shields.io/github/v/release/VladimirVovi/OpenWrtApp-Android?include_prereleases&color=007ec6&label=release)](https://github.com/VladimirVovi/OpenWrtApp-Android/releases)
[![OpenWrt](https://img.shields.io/badge/OpenWrt-25.12-007ec6?logo=openwrt&logoColor=white)](https://openwrt.org/)
[![LTE / 4G](https://img.shields.io/badge/Modem-LTE%20%2F%204G-555555)](#)
[![License](https://img.shields.io/badge/license-AS%20IS-4c1)](LICENSE)

</div>

![OpenWrtApp Preview](banner1.png)

**OpenWrtApp** is an Android app for managing routers running OpenWrt from your phone. It lets you configure the router, manage services, and work with a modem directly over your local network without opening a browser every time or typing addresses manually.

> **Status:** Active beta. UI, architecture, and features may change. Tested on **OpenWrt 25.12** builds (including `25.12.6`).

## Features

* **Overview Dashboard:** Connection status, WAN/modem state, 2.4 GHz and 5 GHz Wi-Fi, connected client count, public IP, SoC temperature, CPU load, RAM usage, and `/overlay` storage.
* **Home Screen:** Quick shortcuts to key sections (wireless, interfaces, firewall, reboot, etc.) with customizable items and order.
* **LuCI Inside the App:** Access to system sections in an adapted dark theme with `Save & Apply` controls.
* **Services & Packages:** View installed services (`Podkop`, `Whitelist`, etc.) with start, stop, restart, and settings access.
* **Network Monitoring:** Live traffic charts, system load graphs, and interface status.
* **SSH Speed Test:** Measures `Download`, `Upload`, `Ping`, and `Jitter` directly from the router over SSH, avoiding phone Wi-Fi and hardware bottlenecks. Includes preset test servers (Yandex CDN, Selectel, MegaFon, Tele2, Beeline, MTS, Rostelecom, Dom.ru, SkyNet), custom server support, and history.
* **LTE/4G Modem Support:** Signal metrics (`RSRP`, `SINR`, `RSRQ`, `RSSI`), cell info (`4G` / `4G+ CA`, `Band`, frequency in MHz, `EARFCN`, `PCI`), `Band Lock`, and mobile data toggle.

## Security & Local Operation

* The app communicates strictly within your local network directly with your router and modem. There are no cloud servers, relays, or telemetry.
* Credentials and keys are stored locally on your device.
* Before posting logs in `Issues` or `Discussions`, strip passwords, SSH keys, IP/MAC addresses, and device identifiers (`IMEI`, `IMSI`, `ICCID`).

## Terms & Disclaimer

* Provided free of charge **"AS IS"**, without warranties of any kind.
* Changing network settings, firewall rules, services, and locking modem bands (`Band Lock`) is done at your own risk. Applying bands or restarting the mobile interface causes a temporary connection drop.
* Mentions of third-party software and hardware (`OpenWrt`, `LuCI`, `Huawei`, `Keenetic`, etc.) are for compatibility reference only.
