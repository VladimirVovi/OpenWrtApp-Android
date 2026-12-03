# OpenWrtApp

🌐 **Language / Язык:** [Русский](README.md) | **English**

<div align="center">

[![ANDROID | DOWNLOAD APK](https://img.shields.io/badge/ANDROID-DOWNLOAD%20APK-2ea44f?style=for-the-badge&logo=android&logoColor=white)](https://github.com/VladimirVovi/OpenWrtApp-Android/releases/latest)

[![Release](https://img.shields.io/github/v/release/VladimirVovi/OpenWrtApp-Android?include_prereleases&color=007ec6&label=release)](https://github.com/VladimirVovi/OpenWrtApp-Android/releases)
[![OpenWrt](https://img.shields.io/badge/OpenWrt-25.12-007ec6?logo=openwrt&logoColor=white)](https://openwrt.org/)
[![LTE / 4G](https://img.shields.io/badge/Modem-LTE%20%2F%204G-555555)](#)
[![License](https://img.shields.io/badge/license-AS%20IS-4c1)](LICENSE)

</div>


![OpenWrtApp Preview](banner.png)

**OpenWrtApp** is a full-featured mobile control center for routers running **OpenWrt** firmware, designed to eliminate the need to open a browser, type local addresses, and navigate a desktop web interface for everyday configuration. All management of your home or office network, system services, and connected hardware is unified in a fast, clean Android application.

> **Development Status & Test Environment:** This software is currently in active beta testing. Architecture, UI, and feature sets are subject to change without prior notice. Development and verification were conducted on **OpenWrt 25.12** (including `25.12.6`) paired with a **Huawei B636-336** (`636-336`) LTE router/modem.

## Key Features

### Full 100% Access to All OpenWrt Features Without a Browser
* **Visual Overview Dashboard:** Real-time network topology (uplink source, WAN/modem status, 2.4 GHz and 5 GHz Wi-Fi radios, connected client count), external public IP address, SoC temperature, CPU load, RAM utilization, and Flash storage (`/overlay`) status.
* **Customizable Home Screen:** Configurable quick-access shortcuts to system sections (Wireless, Network Interfaces, Firewall, Reboot, and more) with custom selection and ordering.
* **Integrated Dark-Themed LuCI Panel:** Full access to all system sections and subsections inside the app with an adapted dark UI and convenient `Save & Apply` controls, stripped of redundant headers.
* **Services & Extensions Management:** Automatic detection and indexing of installed packages from the Services menu (`Podkop`, `Whitelist`, etc.) with one-tap start, stop, restart, and configuration access.
* **Real-Time Network Monitoring:** Live traffic charts, system load graphs, and interface status inspection.

### Direct Speed Test Executed on the Router
* **Accurate Router-Side Measurement:** `Download`, `Upload`, `Ping`, and `Jitter` are measured directly from the router via **SSH**. This eliminates bottlenecks caused by weak phone Wi-Fi signals, background mobile tasks, or smartphone wireless chipset limitations.
* **Server Selection & Measurement Log:** Pre-configured Russian test nodes (Yandex CDN, Selectel, MegaFon, Tele2, Beeline, MTS, Rostelecom, Dom.ru, SkyNet), custom server support, visual speedometer gauge, and measurement history with min/max/average statistics.

### Deep Integration with LTE/4G Modems (External Huawei & Internal OpenWrt Modems)
* **Real-Time Radio Telemetry:** Continuous monitoring of key radio metrics — `RSRP`, `SINR`, `RSRQ`, and `RSSI` with signal quality grading, session peak tracking, and historical trend charts.
* **Cell Tower & Carrier Diagnostics:** Displays carrier name, network standard (`4G` / `4G+ CA`), active frequency band (`Band`), carrier frequency in MHz, `EARFCN`, and `PCI` — essential metrics for aligning external directional MIMO antennas.
* **Frequency Band Control (`Band Lock` / Carrier Aggregation):** Reads modem-supported hardware bands and switches between automatic mode and manual locking of specific bands (`B1`, `B3`, `B7`, `B8`, `B20`, `B38`, `B40`, etc.) in one tap.
* **Mobile Data Control:** Instant toggle for mobile data connectivity on external Huawei modems without accessing their native web interface.

## Security Architecture & Privacy

* **Isolated Local Perimeter:** The application communicates exclusively and directly with your router and modem over local network protocols. No cloud gateways, intermediate backend servers, or relays are used.
* **Zero Telemetry (`Zero-Knowledge`):** The app does not collect, analyze, log, or transmit credentials, session tokens, IP addresses, or network topology data to third parties. All authentication data is stored locally in encrypted device storage.
* **Diagnostic Report Sanitization:** When submitting bug reports to `Issues` or `Discussions`, please anonymize diagnostic logs by removing or masking passwords, SSH keys, public IP addresses, MAC addresses, and hardware identifiers (`IMEI`, `IMSI`, `ICCID`).

## Disclaimer & Terms of Use

* **Provided "AS IS":** This software is distributed free of charge on an "AS IS" basis without warranties of any kind, express or implied, including merchantability, fitness for a particular purpose, or compatibility with non-standard hardware configurations.
* **Operational Responsibility:** Modifying network configurations, firewall rules, system services, and modem frequency bands (`Band Lock`) is performed at the user's sole discretion and risk. Applying new frequency bands or restarting the mobile interface causes a temporary connection drop and does not guarantee attachment to a specific cell tower.
* **Trademarks:** References to third-party brands, firmware, and hardware (`OpenWrt`, `LuCI`, `Huawei`, `Keenetic`, etc.) are used solely for descriptive purposes to indicate technical compatibility.
