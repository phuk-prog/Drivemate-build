package com.drivemate.app;

/** Current user help. Describes capabilities and limits, without claiming device validation. */
final class AppHelp {
    private AppHelp(){}
    static final String ABOUT =
            "DriveMate uses its own map renderer and calculates routes on your phone from installed regional data. "
            + "Map display downloads and routing areas are different: a visible road does not guarantee a route is available.\n\n"
            + "ETA is an estimate. Local routes have no live traffic prediction. Optional TomTom fallback and nearby incident reports require your consent, a valid key and a connection.\n\n"
            + "Active navigation can continue with the screen off or another app in front. Android may stop the process; uninterrupted guidance is not guaranteed.\n\n"
            + "Map checksum verification confirms file integrity, not road legality or safety. Device and real-road validation remain necessary.\n\n"
            + "Map data © OpenStreetMap contributors (ODbL 1.0). Original DriveMate code is proprietary and source-visible.";
    static final String GUIDE =
            "GET STARTED\nSet up your journey while parked. Allow precise location, search for a place or postcode, choose a result and review the route. Tap Start explicitly. Cancel clears a preview; End stops navigation.\n\n"
            + "OFFLINE MAPS\nIn Settings → Offline maps, download an area covering both ends and the route between them. Routing stays inside one installed regional graph. Visual map downloads do not install routing data. Offline search depends on the names and addresses in installed data; missing results do not mean a place does not exist. Downloads may require unmetered Wi-Fi.\n\n"
            + "AVOID ROADS\nBefore planning, open Settings → Routes and traffic → Avoid roads. Choose motorways and motorway links, ferries or mapped unpaved roads, then Save. Clear any current route before changing them. Unknown surfaces may remain. Maps without road tags cannot apply avoidance; restricted requests do not use an unrestricted online fallback. A route may be unavailable.\n\n"
            + "ETA AND TRAFFIC\nEstimate · no live traffic means local planned timing, not a congestion prediction. Traffic estimates show when they were fetched. After eight minutes they are labelled outdated; recalculate to request a new estimate if the relevant service is available. Nearby incident icons do not prove an incident affects your route or that your ETA includes it.\n\n"
            + "VOICE AND BACKGROUND\nNavigation speech uses Android text-to-speech. Use Voice to change the mode and Repeat to hear a confirmed next instruction. Screen-off guidance uses an ongoing navigation service; Android permissions, audio settings and process restrictions can interrupt it. After the app is stopped, reopen it and review any resumed journey.\n\n"
            + "OPTIONAL ONLINE SERVICES\nTomTom fallback and incident reports are off by default. Enabling them can send searches and location bias, route endpoints and the nearby traffic area to TomTom. Its key permissions, quotas and availability apply. Voice search uses your phone's speech recogniser and may need an internet connection.\n\n"
            + "IF SOMETHING IS MISSING\nCheck precise location, installed routing coverage and the estimate's traffic label. Do not assume a missing speed limit or hazard means none exists. Share diagnostics from Settings if needed; that report is designed to omit coordinates and destination names. Always follow actual road signs and conditions.";
}
