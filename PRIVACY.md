# Privacy

RomM Sync has no ads, analytics or accounts of its own, and its maker receives nothing from it.

- **Your RomM server** gets what the app is for: games, their updates and DLC, firmware, saves, states and notes you sync or upload, the device's model name, an identifier made up by the app, and the app's version.
- **Play time**, only if you turn it on: your RomM server also gets which of its games you played on this device, when and for how long, and, if you turn that on too, the screenshots you took meanwhile. For this the app asks Android which app is in front and when the screen is on; of that, it keeps and sends only the times of games. It also uses it, on the device alone, to not replace the save of a game you're playing. An admin of the server can see them.
- **Android games** you back up go to your RomM server too: the app, its name and version, and what can be reached of its data. With root that's everything the game keeps, which can include the account you're signed in to in it. Whoever can read your saves on RomM could use that. The app looks at which apps are installed only on the device.
- **Metadata sources** (IGDB, MobyGames, ScreenScraper, SteamGridDB, LaunchBox, Flashpoint, Steam, Demozoo and Libretro) are contacted only on the Match page, to show the covers RomM found there. They see your IP address and which covers are loaded.
- **GitHub** is asked once a day, as you open the app, whether a new version of it is out, and the update is downloaded from there if you say so. It sees your IP address and the app's version. Turn it off in Settings, under About.
- **On the device** the app keeps its settings, the sign-in (encrypted), hashes of your games, a history of transfers and of games played and a cache of covers. Uninstalling removes them. Backups of saves in `RomM Sync/Backups` stay until you delete them.

Disconnect removes the sign-in from the device and asks RomM to delete it too.
