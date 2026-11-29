# Future Magic Deck: permission justifications for store review

Package com.futuremagic.deck. Copy the text below into each store's permissions or "sensitive permissions"
form. Every permission is used only when the player turns the matching feature on; none is used for ads,
analytics or tracking (the app has neither).

| Permission | Why the app needs it | Where in the code |
|---|---|---|
| MANAGE_EXTERNAL_STORAGE (+ READ/WRITE_EXTERNAL_STORAGE on old Android) | Games, Steam libraries, Proton prefixes and mods live in folders the player picks on shared storage or SD cards; Windows games must read and write them in place, which scoped storage cannot do. Asked for on its own screen, never at first launch. | storage/AllFilesAccess.kt |
| QUERY_ALL_PACKAGES | The launcher home lists installed Android games next to Steam games, and detects companion apps (shortcuts companion, controller apps, rival game clients). | HomeApp.kt, RivalClients.kt |
| REQUEST_INSTALL_PACKAGES | Installs the app's own signed updates (checked against the Future Magic release key) and the bundled shortcuts companion APK. | update/SelfInstaller.kt |
| REQUEST_DELETE_PACKAGES | Lets the player uninstall an Android game from the launcher's game menu (system confirmation dialog). | HomeApp.kt, StoreDownloadService.kt |
| SYSTEM_ALERT_WINDOW | Optional floating assistant window over games (the agent pet); off by default. | ui/AgentPetWindows.kt |
| WRITE_SETTINGS | Optional: the brightness slider in Steam's quick-access menu sets the phone's screen brightness; only after the player grants it on the system screen. | runtime/DeviceControlsComponent.kt |
| FOREGROUND_SERVICE_SPECIAL_USE / DATA_SYNC / MEDIA_PLAYBACK | The Linux game session must keep running while the player switches apps (specialUse, subtype declared in the manifest); game and runtime downloads (dataSync); the soundtrack player (mediaPlayback). | session/SessionService.kt, StoreDownloadService.kt, playback/SoundtrackService.kt |
| CAMERA | Optional hand tracking and AR glasses camera features; asked only when the player opens them. | HandTracking.kt, TrackingCameras.kt |
| RECORD_AUDIO / MODIFY_AUDIO_SETTINGS | In-game voice chat and microphone passthrough to games; the voice command for the agent. Asked only when used. | SessionService.kt, AgentVoiceSetup.kt |
| ACCESS_FINE/COARSE_LOCATION, ACCESS/CHANGE_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE | Android requires location to scan Wi-Fi for local game streaming / PC discovery; no location is read or stored. | WifiDiscovery.kt |
| BLUETOOTH, BLUETOOTH_CONNECT | Game controllers and headsets. | input/* |
| KILL_BACKGROUND_PROCESSES | Frees memory by stopping the background processes of other game clients (a fixed list of rival launchers) before a game starts. | RivalClients.kt |
| HIGH_SAMPLING_RATE_SENSORS | Gyro aiming and head tracking at full rate. | input/*, spatial/* |
| POST_NOTIFICATIONS, WAKE_LOCK, VIBRATE, REORDER_TASKS, INTERNET, ACCESS_NETWORK_STATE | Download and session notifications, keeping the session awake, controller rumble, returning to the session, downloading games and runtime. | — |

Notes
- targetSdk is 34. Google Play requires 35+ for new apps; GitHub, itch.io, APKPure and the Future Magic
  Store do not. Raising it needs compileSdk 35/36 and a device pass for Android 15 edge-to-edge insets on
  every screen (screen-reader focus order can change), so it is left for after the device test round.
- Play would additionally require the "All files access" and "Query all packages" declaration forms;
  APKPure and itch.io only need the description text above.
