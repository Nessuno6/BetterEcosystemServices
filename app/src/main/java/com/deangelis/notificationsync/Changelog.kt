package com.deangelis.notificationsync

/** What changed in each release, newest first. Shown from About → Changelog. */
object Changelog {
    data class Release(val version: String, val changes: List<String>)

    val releases = listOf(
        Release(
            "4.0.0",
            listOf(
                "True modular plugin architecture: Better Ecosystem Services Core now handles only pairing, encrypted transport, Wi-Fi Direct, Firebase relay, and plugin management with zero feature permissions",
                "All 7 services (Notification sync, Smart Calendar Sync, Screen sharing, Second screen, Storage, Connected devices, and Intelligence sync) now run as standalone plugin APKs with their own One UI 9 interfaces, settings, and independent GitHub updates",
                "Seamless automatic one-time migration of existing v3 settings into each standalone plugin on first connection",
                "Wayfinder SAF storage provider moved cleanly into the standalone Storage plugin while keeping zero-breakage bridges for BentoBar, System Intelligence, and Better Ecosystem Services for Windows",
            ),
        ),
        Release(
            "3.3",
            listOf(
                "Custom One UI 9 adaptive launcher icons (including themed monochrome icons) for all 6 installable plugins",
            ),
        ),
        Release(
            "3.1",
            listOf(
                "Connected devices plugin: share battery levels of your devices and their connected accessories (earbuds, watches, mice, keyboards) over encrypted Wi-Fi, Wi-Fi Direct, or Firebase",
                "Built-in bridge for BentoBar so its Device batteries widget and bar item use Better Ecosystem Services directly",
            ),
        ),
        Release(
            "3.0",
            listOf(
                "Works with your PC: pair Better Ecosystem Services for Windows to get your notifications there",
                "Smart Calendar Sync, a new service: your PC finds the plans in your chats and adds them to your calendar",
                "Review the events your PC proposes, read its daily summaries and ask it for either right now",
                "Your PC can add events to a calendar on this phone, such as Samsung Calendar",
                "Notifications for a PC that's off wait on this phone and reach it when it's back",
                "Storage: browse your devices' files and move them between them",
                "Clipboard sync: copy on one device, paste on another (Settings → General)",
                "Internet sync comes on by itself when one of your devices leaves your trusted Wi-Fi",
            ),
        ),
        Release(
            "2.5",
            listOf(
                "Screen mirroring and app casting are now one service: Screen sharing",
                "Root and Shizuku are in Settings → General",
                "Second screen works with Samsung DeX and Smart View from a Galaxy phone",
                "Phones can be a Second screen too",
                "Wi-Fi Direct is now only used for screen mirroring and app casting",
            ),
        ),
        Release(
            "2.4",
            listOf(
                "Second screen: use this device as a wireless display for your PC",
                "Choose the resolution and scaling in Settings → Second screen",
            ),
        ),
        Release(
            "2.3",
            listOf(
                "Cast apps and mirrored screens can open in a pop-up window",
                "Shizuku works as an alternative to root",
                "Device links tile in the quick panel to pause every connection",
            ),
        ),
        Release(
            "2.2",
            listOf(
                "App casting: use one of your device's apps on another device, while the first one stays free",
            ),
        ),
        Release(
            "2.1",
            listOf(
                "Screen mirroring: show and control a device's whole screen from another one, with its sound",
            ),
        ),
        Release(
            "2.0",
            listOf(
                "New name: Better Ecosystem Services",
                "New home with a page for each service, and a new look",
            ),
        ),
        Release(
            "1.5",
            listOf(
                "Works with LiveBridge and similar Live Updates apps",
                "Trusted Wi-Fi networks: internet sync turns on everywhere else",
            ),
        ),
        Release(
            "1.4",
            listOf(
                "Layouts for tablets, foldables and desktop mode",
                "Lower battery use",
            ),
        ),
        Release(
            "1.3",
            listOf(
                "Sync more than two devices, and choose which devices each app syncs to",
                "Notification history and app lock",
            ),
        ),
        Release(
            "1.2",
            listOf(
                "Internet sync: notifications reach your devices when they're apart",
            ),
        ),
        Release(
            "1.1",
            listOf(
                "Music and video players you can control from the other device",
                "Quick reply for messaging apps",
            ),
        ),
        Release(
            "1.0",
            listOf(
                "Notifications from one device show up on the other, end-to-end encrypted",
            ),
        ),
    )
}
