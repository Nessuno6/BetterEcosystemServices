package com.deangelis.notificationsync

/** What changed in each release, newest first. Shown from About → Changelog. */
object Changelog {
    data class Release(val version: String, val changes: List<String>)

    val releases = listOf(
        Release(
            "3.9.4",
            listOf(
                "Wi-Fi Direct is now only for screen mirroring and app casting: notifications no longer use it, even when your devices aren't on the same Wi-Fi (they sync over the internet instead)",
                "The Wi-Fi Direct switch is gone from Settings → General; the Nearby devices permission it needs is in Screen mirroring and App casting settings",
            ),
        ),
        Release(
            "3.9.3",
            listOf(
                "Fixed: Second screen didn't start on phones with Android 17 (the receiver stopped right away); the phone can now be your PC's screen too",
                "The PC's picture opens in landscape on a phone, filling the screen",
            ),
        ),
        Release(
            "3.9.2",
            listOf(
                "Second screen works with Samsung Wireless DeX and Smart View from a Galaxy phone: DeX runs full screen on this device at 1080p, and touching it controls DeX",
                "Fixed: a phone connecting to this device (rather than a PC) was never answered, because this device couldn't tell which address the phone had",
                "While the Second screen page is open, your other devices also pause their Wi-Fi Direct link, so DeX no longer asks you to turn Wi-Fi Direct off",
            ),
        ),
        Release(
            "3.9.1",
            listOf(
                "Second screen only accepts connections while its page is open: no switch to remember, and your PC can't find this device the rest of the time. A connection that's already going carries on after you leave the page",
            ),
        ),
        Release(
            "3.9",
            listOf(
                "Second screen: choose the resolution your PC uses, from 1080p up to this screen's own (2560 × 1600 on a Galaxy Tab S11), and how large Windows draws things on it (100 to 200 %), in Settings → Second screen",
                "The PC's picture now opens full screen, and can stretch to fill the screen when it's a different shape",
                "Removed showing this device's desktop on another screen: Second screen is now only about using this device as a screen for your PC",
            ),
        ),
        Release(
            "3.8",
            listOf(
                "Second screen can now turn this device into a wireless display, like Samsung's Second Screen but without needing Samsung: on a Windows PC press Win+K and choose this device, then extend or duplicate your desktop onto it",
                "Works with anything that casts over Miracast (Windows PCs, many phones). Picture up to 1080p at 60 fps, with the PC's sound",
                "While it's on, Wi-Fi Direct between your own devices pauses, since a device can only be in one Wi-Fi Direct group at a time",
                "Needs root or Shizuku on the receiving device",
            ),
        ),
        Release(
            "3.7.1",
            listOf(
                "Second screen is now a service of its own on Home, with its own settings and developer options, instead of a page inside App casting",
            ),
        ),
        Release(
            "3.7",
            listOf(
                "New in App casting: Second screen. Like Samsung's Second Screen and DeX, this device gets a whole second desktop where any of its apps opens in a window, shown on a bigger screen while this device stays free",
                "Show it on one of your devices (use it there by touch), on a TV or adapter with Miracast, on a Windows PC set to \"Project to this PC\", or on a Chromecast",
                "On large screens One UI's own DeX desktop runs there; otherwise the app adds a taskbar to open apps, switch, snap, maximize, close or send a window back to this device",
                "On a TV, use this device as the remote: touch a live picture of the second screen (from the notification or the Second screen page)",
                "A Chromecast plays the second screen as live video a few seconds behind, so it suits showing things more than typing",
                "Needs root or Shizuku on the device whose desktop it is, like app casting",
            ),
        ),
        Release(
            "3.6",
            listOf(
                "Screen mirroring and app casting now always link over Wi-Fi Direct while they run, and close the link when they end",
                "The confusing \"Use Wi-Fi Direct on the same Wi-Fi\" developer option is gone; Developer options → General shows Wi-Fi Direct's status instead",
                "Shizuku moved to Settings → Screen mirroring and App casting; root stays in Developer options",
                "Your devices now find each other on a phone's hotspot (Auto Hotspot) and sync directly over it, instead of only through the internet",
                "The app is now com.deangelis.betterecosystemservices, to match its name. It installs as a new app: sign in to internet sync again and turn its permissions back on",
            ),
        ),
        Release(
            "3.5",
            listOf(
                "New Device links tile in the quick panel: cuts every connection the app has in one tap (and brings them back), for when another feature needs your Wi-Fi to itself",
                "Fixed: with one device on mobile data and the other offline, Wi-Fi Direct could keep trying in the background and break Samsung's Auto Hotspot or using the phone as a toolbar in Samsung Notes until both devices restarted",
                "Wi-Fi Direct no longer starts on its own on mobile data or on a hotspot, where it made the phone ask to disconnect Wi-Fi Direct devices before Auto Hotspot could turn on (and Auto Hotspot failed while nobody answered)",
                "Wi-Fi Direct also gives Auto Hotspot a minute to link your devices first, and waits longer after each try that finds nobody",
            ),
        ),
        Release(
            "3.4.1",
            listOf(
                "Fixed: a mirrored screen or cast app could stay black when it opened right away (most often in a pop-up window)",
                "The Shizuku option no longer keeps saying Shizuku isn't running once it has started",
            ),
        ),
        Release(
            "3.4",
            listOf(
                "App casting feels much quicker: touches, drags and scrolls now follow your finger live instead of happening after you lift it",
                "The keyboard now opens inside a cast app, on the device you're using it from, instead of on the other device's screen",
                "Typing on a hardware keyboard goes to the cast app",
                "A cast app or mirrored screen can open in a pop-up window you can move and resize (Settings → Screen mirroring or App casting; on by default on tablets)",
                "A cast app is laid out again for its window as you resize it, like an app of this device",
                "A cast app and a mirrored screen can be open at the same time, in separate windows",
                "After a Wi-Fi hiccup, casting and mirroring jump straight back to live instead of playing behind",
                "Wi-Fi power saving is kept off while streaming, which removes random stutters (fully with root)",
                "Shizuku works as an alternative to root for screen mirroring and app casting (Developer options)",
                "Automatic internet sync now also turns on when one of your devices can't be reached on your trusted Wi-Fi, and off again once it's back",
            ),
        ),
        Release(
            "3.3.2",
            listOf(
                "Fixed: devices that lost each other (often after casting) now reconnect on their own instead of staying disconnected",
                "Fixed: a leftover Wi-Fi Direct link could stay open in the background after the app updated or restarted, slowing down your Wi-Fi; it's now closed when it isn't needed",
                "Casting and mirroring use less Wi-Fi bandwidth, so your devices' other traffic keeps flowing while you stream",
            ),
        ),
        Release(
            "3.3.1",
            listOf(
                "Fixed: the app no longer crashes when you cast another app while one is already being cast",
                "Casting another app now switches over smoothly: the screen on your other device stays open and shows the new app",
                "Fixed: a cast or mirrored screen opened a few seconds late no longer stays black",
            ),
        ),
        Release(
            "3.3",
            listOf(
                "App casting: send one of this device's apps to another device and use it there, on its own screen, while the rest of this device stays free",
                "The app runs on a separate display and streams live to the other device, with full touch control and the navigation buttons",
                "Pick a device, then \"Cast my app there\" (one of your apps) or \"Use its app here\" (one of theirs)",
                "Needs root on the device that runs the app (Developer options → App casting)",
                "Works over the same Wi-Fi or Wi-Fi Direct, encrypted with your pairing code; never over the internet",
                "The device you pick for casting now stays selected as you browse apps",
            ),
        ),
        Release(
            "3.2",
            listOf(
                "New name and icon: Notification Sync is now Better Ecosystem Services",
                "Screen mirroring: show a device's whole screen on another one, live, in either direction",
                "Control the mirrored device by touch, with Back, Home and Recent apps buttons (turn on Remote control in Accessibility settings on the device being shown)",
                "Mirroring controls: Recent apps, Home and Back like One UI's navigation bar, plus buttons to open the other device's notifications and quick settings",
                "Its sound plays on the device you're watching from",
                "Ask for another device's screen from here: it gets a notification to allow it",
                "Picture quality in Settings → Screen mirroring: 720p, 1080p or the screen's full resolution",
                "Works over the same Wi-Fi or Wi-Fi Direct, encrypted with your pairing code; never over the internet",
                "With root (Developer options), sharing starts without Android's prompt and remote control switches itself on",
            ),
        ),
        Release(
            "3.1",
            listOf(
                "Wi-Fi Direct: when your devices can't find each other on a Wi-Fi network (public Wi-Fi, or no Wi-Fi at all), nearby devices now link up directly, with no router or internet",
                "Joins on its own, without invitations to accept: the link's name and password come from your pairing code, and it's encrypted like everything else",
                "Only runs while it's needed and closes when nobody is using it; steps aside while Quick Share or screen casting use Wi-Fi Direct",
                "Turn it on or off in Settings → General → Wi-Fi Direct (it asks for access to nearby devices)",
                "Devices show how they're connected: same Wi-Fi, Wi-Fi Direct or internet",
            ),
        ),
        Release(
            "3.0",
            listOf(
                "New home: the app is now a set of services for your devices, starting with Notification sync, with Screen mirroring and App casting coming next",
                "New bottom bar: Settings, Home and About (plus Developer when it's on)",
                "Each service has its own page explaining what it does, with its options right below",
                "Settings split into General (pairing, devices, app lock, internet sync) and a page for each service",
                "Developer options split the same way, with a new root access option for screen mirroring and app casting on rooted devices",
                "One changelog, in About",
                "Reworked back gesture: the page shrinks and follows your finger from either edge with the previous page showing behind, then slides away when you let go, or settles back if you change your mind",
                "Going back returns you to the same scroll position you left, and the tablet side rail no longer makes pages jump sideways",
                "New icons and app logo",
            ),
        ),
        Release(
            "2.0",
            listOf(
                "Works with LiveBridge and similar apps that turn notifications into Live Updates: dismissing their copy on another device now dismisses the original notification it was made from",
                "Fixed: a dismissed LiveBridge notification no longer bounces back on your other device when LiveBridge has already removed the original",
                "LiveBridge's own \"background mode\" notification is no longer synced to your other devices",
            ),
        ),
        Release(
            "1.9",
            listOf(
                "Fixed: notifications now sync on public Wi-Fi (cafés, hotels, airports), which keeps devices from seeing each other",
                "Trusted Wi-Fi networks: automatic internet sync stays off only on the networks you trust, like your home, and switches on everywhere else",
                "Trust the Wi-Fi you're on with one tap, or add networks by name, in Settings → Internet sync",
                "Welcome page on first launch explaining how the app works, also in Settings → How it works",
                "Privacy: internet sync never stores your notifications. They're only handed to devices that are online and deleted from Firebase within 30 seconds, delivered or not",
                "Lower battery use: the app no longer holds a Firebase connection open while internet sync is off",
                "Lower battery use: fast-updating persistent notifications (downloads, players, navigation) are sent at most once a second",
            ),
        ),
        Release(
            "1.8",
            listOf(
                "Fixed: playing music or a video on one device no longer pulls your Galaxy Buds over to the device showing its synced player",
                "Synced players always show the device that's actually playing as the output, even with remote volume control turned off",
            ),
        ),
        Release(
            "1.7",
            listOf(
                "Adaptive layouts: a side navigation rail on tablets, unfolded foldables and desktop mode; the bottom bar on phones",
                "Resizes smoothly when you rotate, fold or split the screen",
            ),
        ),
        Release(
            "1.6",
            listOf(
                "Automatic internet sync: off while you're on Wi-Fi, on when you leave it",
                "Lower background battery use: device discovery pauses once your devices are connected",
                "Subtle haptic feedback on taps, switches and tabs",
                "General bug fixes",
                "UX and UI polish",
            ),
        ),
        Release(
            "1.5",
            listOf(
                "Sync more than two devices: every device with your pairing code syncs with all the others",
                "Devices tab: see which devices are connected and turn sync with each one on or off",
                "Per-app routing: choose which devices each app's notifications sync to (e.g. one app only to a specific phone)",
                "History tab: notifications received and sent in the last 30 days, searchable, saved only on this device",
                "App lock: fingerprint, face or screen lock to open the app, with a choice of when it relocks",
                "Choose your own pairing code, or let the app suggest a strong 32-character one",
                "The pairing code is hidden until you tap the eye",
                "Internet sync gives each device its own inbox (update the app on all your devices)",
            ),
        ),
        Release(
            "1.4",
            listOf(
                "Internet sync: when your devices aren't on the same Wi-Fi, notifications go through Firebase, still encrypted with your pairing code",
                "Sign in with Google to turn on internet sync",
                "Firebase quota in Settings: estimated traffic this month and devices online",
                "Internet sync turns itself off at 7.5 GB of estimated traffic in a month",
                "Changelog (you're reading it)",
                "Icon-only bottom bar",
                "Predictive back: swipe from the edge to preview the previous screen before letting go",
            ),
        ),
        Release(
            "1.3",
            listOf(
                "Music and video players are mirrored as real players: play, pause, skip and seek control the other device",
                "Optional: volume buttons control the other device while its player is active",
                "Per-app choice to keep a notification on the other device when you dismiss it",
                "Show system apps in the app list",
                "Every mirror says which device it came from",
                "Mirrors of persistent notifications can be dismissed exactly like the original",
                "Swiping away a group of mirrors now clears the originals too",
            ),
        ),
        Release(
            "1.1",
            listOf(
                "Persistent notifications split into categories (media, video, calls, navigation, downloads, workouts, timers, other), each with its own icon and channel",
                "Live notifications stay live on the other device",
                "Quick reply for messaging apps, with AI reply suggestions by Gemini Nano on supported devices",
                "One UI bottom navigation and a Settings page",
            ),
        ),
        Release(
            "1.0",
            listOf(
                "Notifications from one device show up on the other over Wi-Fi",
                "End-to-end encryption with a pairing code",
                "Choose which apps to sync",
            ),
        ),
    )
}
