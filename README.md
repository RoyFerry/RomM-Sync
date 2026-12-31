<p align="center"><img src="design/icon.svg" width="96" alt=""></p>

<h1 align="center">RomM Sync</h1>

<p align="center">
A tool to help keep an Android handheld's games, saves and save states in step with your <a href="https://github.com/rommapp/romm">RomM</a> server.
</p>

<p align="center">
<a href="https://github.com/AnotherDollar/RomM-Sync/releases/latest"><b>Download</b></a> ·
<a href="#features">Features</a> ·
<a href="#screenshots">Screenshots</a> ·
<a href="#getting-started">Getting started</a> ·
<a href="#more">More</a>
</p>

![Home on an AYN Odin 3: a random pick, the library at a glance, and the games last added to RomM](docs/img/odin-home.webp)

> [!IMPORTANT]
> RomM Sync is in beta. It's generally stable, but some features, such as Android game backup and restore, are less tested.

> [!NOTE]
> This is an unofficial app, not made or supported by the RomM project. Please report problems [here](https://github.com/AnotherDollar/RomM-Sync/issues), not to them.

## Features

<table>
<tr>
<td><b>Games</b></td>
<td>Download from RomM or upload to it, with updates, DLC and mods.</td>
</tr>
<tr>
<td><b>Saves</b></td>
<td>Sync saves and save states both ways, automatically. Whatever a sync replaces on the device is backed up first.</td>
</tr>
<tr>
<td><b>Android games</b></td>
<td>Back them up to RomM and install them on another device.</td>
</tr>
<tr>
<td><b>Extras</b></td>
<td>Patches, firmware, screenshots, notes, achievements and play time.</td>
</tr>
<tr>
<td><b>Server</b></td>
<td>RomM's statistics, activity and log, game matching and compression.</td>
</tr>
</table>

[FEATURES.md](FEATURES.md) covers each in full, with its limits.

## Screenshots

<table>
<tr>
<td width="50%"><img src="docs/img/nova-platform.webp" alt="The Dreamcast page, with 6 games on both the device and RomM"></td>
<td width="50%"><img src="docs/img/nova-saves.webp" alt="The Saves page, with automatic sync on and a schedule of every 6 hours"></td>
</tr>
<tr>
<td align="center">A platform's games · Retroid Pocket Nova</td>
<td align="center">Save sync · Retroid Pocket Nova</td>
</tr>
<tr>
<td colspan="2"><img src="docs/img/odin-game.webp" alt="A game's page: its cover, and buttons to sync its saves or delete it"></td>
</tr>
<tr>
<td colspan="2" align="center">A game's page · AYN Odin 3</td>
</tr>
</table>

## Getting started

**You need:** your own RomM server, and a device with Android 11 or later. The app comes with no games.

1. **Install** the [latest release](https://github.com/AnotherDollar/RomM-Sync/releases/latest) and allow access to all files.
2. **Connect:** enter your server's address and approve the device in RomM. Plain `http://` addresses need **Allow HTTP** turned on.
3. **Choose folders:** in Settings, check the ROM folders the app found and set your save folders.
4. **Sync:** run the first sync from the Saves page. After that, saves sync on their own.

### Check a download

`apksigner verify --print-certs app-release.apk` should show this SHA-256 digest:

```
e6604aaeac6bbde42aa4d0d39a1d92f5844a0e3feb58ad125808a7d033fdc37f
```

## More

- [Building](BUILDING.md): tests, dependencies and releases
- [Privacy](PRIVACY.md)
- [Security](SECURITY.md)

## AI disclosure

I'm not a programmer by trade, and AI was used heavily to develop this app. It handles your games and saves, so keep your own backups and use it at your own risk. Bug reports and code review are welcome.

## Licence

Copyright (C) 2026 Dollar. Free software under the [GNU AGPL, version 3](LICENSE), without any warranty.

Its icon and look build on [RomM](https://github.com/rommapp/romm)'s, which has the same licence. RomM's name and logo belong to the RomM project.
