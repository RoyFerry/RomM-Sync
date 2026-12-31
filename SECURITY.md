# Security

## Reporting a problem

Please don't open a public issue for a security problem. Use **Report a vulnerability** on this repository's Security tab on GitHub, with what you found, how to reproduce it and the app's version (Settings, About). Only the newest version gets fixes.

Expect a first answer within about a week. One person looks after this app in their spare time, so that's a best effort and not a promise. You'll be told what comes of it, and credited when the fix is out if you'd like to be.

If the button isn't there, open an issue that only asks for a private way to get in touch, without any details of the problem.

## What the app protects, and how

- **The sign-in** is a RomM token, which can change the library and saves of the account that approved it. It's encrypted with a key in Android's Keystore and left out of backups and transfers to a new device. On the few devices whose Keystore doesn't work it's kept unencrypted in the app's private storage, which only root can read. Disconnect asks RomM to delete it.
- **Permissions in RomM** to add platforms, change settings and start scans are asked for only when something needs them.
- **https** is checked as Android does, including certificate authorities you add in Android's settings. For a private certificate, add your own authority there rather than turning on Allow HTTP.
- **Plain http** is off until you allow it. On each new network, a server at an http address first has to give back covers that only your RomM would know, or you're asked if it's yours. That keeps the sign-in from a stranger's server that happens to have the same address. It doesn't encrypt anything: someone on the same network, or in between, can still read or change what's sent. Use https, or a VPN, wherever you don't trust the network.
- **What a server sends** can't be written outside the folders chosen, over an existing game, or past what the device has room for. Saves and states are backed up before they're replaced.

- **Installing Android games** from RomM always goes through Android's own question. The app being installed has to be the one its file name says, and Android refuses one signed by someone else than the one that's installed. Install only what you trust: RomM doesn't check apps.
- **Updates of the app** come from this repository's newest release, over https. The app installs one only if it matches the checksum GitHub gives and is signed with the same key as the app that's here, and Android asks you first.
- **Root** is used only if you turn it on, on the Android games page, and only to read and replace the data of the one game you back up or restore, and to close it first. It comes from a root app, or on Retroid and AYN handhelds from their maker's own root service (pserver), which takes commands from any app on the device whether or not you use it here. Game data from RomM can't be written outside that game's own folders.

The app has access to all files, because games, saves and states can be anywhere. Backups of saves are in shared storage, where other apps with that access can read them.

Restoring the save data of an Android game first backs up what's there, to `RomM Sync/Backups/Android` in shared storage. With root on, that includes the game's private storage, which can hold sign-ins that Android otherwise keeps from other apps. These backups are never deleted by the app. Delete the ones you don't need. Backing a game up to RomM with root on sends its private storage there too.
