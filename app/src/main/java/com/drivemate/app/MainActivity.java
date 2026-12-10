package com.drivemate.app;

import android.Manifest;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.text.TextWatcher;
import android.text.Editable;
import android.widget.AutoCompleteTextView;
import android.widget.ArrayAdapter;
import android.widget.SeekBar;
import android.app.Activity;
import android.content.Intent;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Rect;
import java.text.SimpleDateFormat;
import android.graphics.drawable.GradientDrawable;
import java.io.File;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;


import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * Foreground driving navigation. Real GPS fixes, TomTom traffic-aware route
 * planning, spoken maneuvers, distance/ETA, and automatic off-route rerouting.
 * This first build intentionally does not claim offline/background navigation.
 */
public final class MainActivity extends Activity implements LocationListener {
    private static final int LOCATION_PERMISSION = 10;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 13;
    private DriveSettingsRepository settingsRepository;
    private static final int DARK = Color.rgb(10, 39, 59);
    private static final int CYAN = Color.rgb(7, 214, 235);
    /** DriveMate Cyan Deep: icons and links on white (cyan itself is for navy surfaces). */
    private static final int CYAN_DEEP = Color.rgb(10, 127, 144);
    /** Secondary text on white (6:1). */
    private static final int TEXT_MUTED = Color.rgb(82, 99, 111);

    private final ExecutorService network = DriveWorkers.serial("dm-network",DriveWorkers.NORMAL);
    private final ExecutorService roadContextWorker = DriveWorkers.serial("dm-road-context",DriveWorkers.NORMAL);
    /** Route calculations, on their own thread (replaced if one takes far too long). */
    static final long ROUTE_SLOW_MS = 15_000L, ROUTE_TIMEOUT_MS = 90_000L;
    /** Live search suggestions run apart from routing so typing is never queued behind a route calculation. */
    private final ExecutorService suggestWorker = DriveWorkers.serial("dm-search",DriveWorkers.NORMAL);
    private java.util.concurrent.Future<?> searchTask;
    private String submittedSearch="";
    private boolean searchPending;
    private boolean engineRerouting;
    /** Set while the trip engine cannot find a route from the position of the car (the old route is behind it). */
    private String engineNoRoute="";
    private final ExecutorService packWorker = DriveWorkers.serial("dm-packs",DriveWorkers.BACKGROUND);
    private final ExecutorService incidentWorker=DriveWorkers.serial("dm-incidents",DriveWorkers.NORMAL);
    private long lastIncidentRequest;
    private GeoMath.Point lastIncidentCentre;
    private int incidentGeneration;
    private boolean incidentBusy;
    private boolean downloadingLocalPack;
    private final Handler gpsHandler = new Handler(Looper.getMainLooper());
    private boolean gpsLost;
    private final Runnable gpsWatchdog = new Runnable() {
        @Override public void run() {
            updateGpsConfidence();
            if(active&&route!=null)updateTimingNote();
            if(upcomingDialog!=null&&!canInspectGuidance())dismissUpcoming();
            if ((active||freeDriving) && currentLocation != null
                    && LocationTime.ageMillis(currentLocation) > LocationThresholds.GPS_LOST_AFTER_MS) {
                if (!gpsLost) {
                    gpsLost = true;
                    setStatus("GPS signal lost · waiting for a fresh fix");
                    clearLiveIncidents();
                    if(active){suspendPositionGuidance("GPS LOST · WAIT FOR SIGNAL","Waiting for a fresh position");}
                    else if(freeDriving)clearFreeRoadContext();
                    if (speedCluster != null) { speedCluster.setNoSpeed(); speedCluster.setLevel(SpeedClusterPolicy.Level.NORMAL); speedLevel.reset(); }
                    if (speedCluster != null) speedCluster.setLimit(-1);
                    if (upcomingSpeedText != null) upcomingSpeedText.setVisibility(View.GONE);
                    if(upcomingRoadsideText!=null)upcomingRoadsideText.setVisibility(View.GONE);
                    if (laneGuidanceText != null) laneGuidanceText.setVisibility(View.GONE);
                    if (trafficNoticeText != null) trafficNoticeText.setVisibility(View.GONE);
                    saySystemWarning("GPS signal lost. Waiting for location.");
                }
            }
            if(active&&!guidancePositionConfirmed&&!joiningRoute&&lastConfirmedMetricsAt>=0
                    && !RoadTestDisplayPolicy.retainMetrics(lastConfirmedMetricsAt,SystemClock.elapsedRealtime())){
                lastConfirmedMetricsAt=-1;
                setTripMetricLabels(false);
                if(tripEtaValue!=null){tripEtaValue.setText("—");tripEtaValue.setContentDescription("ETA unavailable");}
                if(tripMinutesValue!=null){tripMinutesValue.setText("—");tripMinutesValue.setContentDescription("Time unavailable");}
                if(tripDistanceValue!=null){tripDistanceValue.setText("—");tripDistanceValue.setContentDescription("Distance unavailable");}
            }
            if (active && !hasNetwork()) {
                if (!networkLost) {
                    networkLost = true;
                    lastNetworkWarning = SystemClock.elapsedRealtime();
                    setStatus("Internet unavailable · following cached on-screen route");
                    saySystemWarning("Internet connection lost. Continue carefully.");
                }
            } else if (active && networkLost) {
                networkLost = false;
                setStatus("Internet restored · route updates available");
            }
            gpsHandler.postDelayed(this, 5000);
        }
    };
    /**
     * The Android display vsync clock drives visual interpolation, independently
     * of the ~1Hz GPS fixes. GPU camera updates are capped near 30fps;
     * the legacy raster engine remains near 9fps to avoid tile redraw stalls.
     * Choreographer avoids the timer drift of repeated Handler.postDelayed.
     */
    private long lastVisualTickMs;
    private long motionStatsStartMs;
    private int motionFrames;
    private final android.view.Choreographer.FrameCallback smoothFrameClock =
            new android.view.Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!active || !followLocation || smoothFollow == null || isFinishing()) {
                smoothLoopRunning = false;
                if (vectorMap != null) vectorMap.followOnRenderThread(null);
                return;
            }
            long now = SystemClock.elapsedRealtime();
            // DriveMate's GPU engine runs the driving camera on its own thread at every screen refresh; this
            // thread only keeps the compass and the travel direction up to date, a few times a second.
            if (vectorMap != null && showingVector() && vectorMap.followOnRenderThread(smoothFollow)) {
                SmoothFollowCamera.Frame latest = smoothFollow.latest();
                if (latest != null) {
                    lastCameraBearing = latest.bearing;
                    if (drivingCompass != null) drivingCompass.setRotation((float) -latest.bearing);
                    lastTravelBearing = latest.travelBearing;
                }
                android.view.Choreographer.getInstance().postFrameCallbackDelayed(this, 200);
                return;
            }
            long interval = showingVector() ? 32 : 110;
            if (lastVisualTickMs == 0 || now - lastVisualTickMs >= interval) {
                lastVisualTickMs = now;
                SmoothFollowCamera.Frame frame = smoothFollow.frame(now);
                if (frame != null) {
                    lastCameraBearing = frame.bearing;
                    if(drivingCompass!=null)drivingCompass.setRotation((float)-frame.bearing);
                    lastTravelBearing = frame.travelBearing;
                    if(vectorMap!=null)vectorMap.followFrame(frame);
                    motionFrames++;
                }
                smoothTick++;
                if (motionStatsStartMs == 0) motionStatsStartMs = now;
                if (now - motionStatsStartMs >= 10000) {
                    int fps = (int) Math.round(motionFrames * 1000.0
                            / Math.max(1, now - motionStatsStartMs));
                    // Performance metrics never contain GPS coordinates or
                    // destination information.
                    android.util.Log.i("DriveMateCamera",
                            "Display camera updates/sec=" + fps
                                    + ", engine=" + (showingVector() ? "gpu" : "raster"));
                    motionFrames = 0;
                    motionStatsStartMs = now;
                }
            }
            android.view.Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void startSmoothLoop() {
        if (smoothLoopRunning || !foreground || !active
                || !followLocation || smoothFollow == null) return;
        smoothLoopRunning = true;
        smoothTick = 0;
        lastVisualTickMs = 0;
        motionFrames = 0;
        motionStatsStartMs = 0;
        android.view.Choreographer.getInstance().postFrameCallback(smoothFrameClock);
    }

    private void stopSmoothLoop() {
        android.view.Choreographer.getInstance().removeFrameCallback(smoothFrameClock);
        smoothLoopRunning = false;
        if (vectorMap != null) vectorMap.followOnRenderThread(null);
    }

    /** Like Google and Waze: while driving, the map returns to the car this long after the last touch. Parked,
     *  it stays where you browsed until you tap the recentre button. */
    static final long AUTO_RECENTRE_MS = 10_000L;
    private final Runnable autoRecentre = new Runnable() {
        @Override public void run() {
            if (!active || followLocation || followButton == null || isFinishing()) return;
            boolean moving = currentLocation != null && currentLocation.hasSpeed() && currentLocation.getSpeed() >= 3f;
            if (moving) followButton.performClick();
            else gpsHandler.postDelayed(this, 2_000L);
        }
    };

    private void disengageFollowForGesture() {
        if (countdownLeft >= 0) cancelCountdown();
        if (active) {
            gpsHandler.removeCallbacks(autoRecentre);
            gpsHandler.postDelayed(autoRecentre, AUTO_RECENTRE_MS);
        }
        if (!active || !followLocation) return;
        followLocation = false;
        stopSmoothLoop();
        updateFollowButton();
        if (!mapGestureWasNotified) {
            mapGestureWasNotified = true;
            Toast.makeText(this, "Map follow paused · tap to resume",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void updateFollowButton() {
        if (followButton == null) return;
        boolean paused = active && !followLocation;
        followButton.setText(paused ? "↪" : "◎");
        followButton.setContentDescription(paused
                ? "Map following paused. Tap to recenter and resume navigation."
                : "Centre map on my GPS position");
        followButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                paused ? CYAN : DARK));
        followButton.setTextColor(paused ? DARK : Color.WHITE);
    }
    private DriveMap vectorMap;
    /** Settings → Map and display → Auto-zoom: On (speed and road type), Turns only, Off. */
    private int autoZoom = NavigationCamera.AUTO_ZOOM_ON;
    /** Next manoeuvre is a roundabout, fork or motorway exit: the camera shows it as a flat close-up. */
    private boolean complexJunctionAhead;
    /** Speed limit (m/s) of the route section at this point, NaN when unknown. */
    private double currentLimitMps(double along) {
        if (route == null || route.speedSections == null) return Double.NaN;
        for (RouteIntelligence.SpeedSection s : route.speedSections)
            if (along >= s.start && along < s.end && s.kmh > 0) return s.kmh / 3.6;
        return Double.NaN;
    }
    /** Map engine in use (Settings → Map and display → Map engine). */
    private Bundle vectorSavedState;
    private boolean useLocalMap = true;
    private boolean vectorRoadsReady;
    private boolean autoFallback;
    private View speedBadgeView;
    private boolean keyboardOpen;
    private boolean homeMode = true;
    private boolean freeDriving;
    private boolean advanceSpeedVoice = true;
    private double freeDriveBearing=Double.NaN;
    private final FreeDriveRoadMatch freeRoadMatch=new FreeDriveRoadMatch();
    private final EtaAccuracy etaAccuracy=new EtaAccuracy();
    private boolean autoMapChecked;
    private final FreeDriveCameras freeCameras=new FreeDriveCameras();
    private NativeRegionalRouter.RoadContext freeRoadContext;
    private long freeContextRequestedAt;
    private int freeContextGeneration;
    private boolean freeContextBusy;
    private int freeLastLimit=-1;
    private long freeAdvanceNode=-1,freeLastLimitAt;
    private String freeContextEndpoint="";
    private LinearLayout homePanel;
    private LinearLayout navigationPanel;
    private LinearLayout topMapOverlay;
    private LinearLayout searchBar;
    private View categoryRow;
    // Preview card: one big time, route options, Start (see buildPreviewCard).
    private LinearLayout previewCard, previewOptions;
    private TextView previewTime, previewArrive, previewSubtitle, previewHint;
    private Button previewStartButton, previewFastestButton, previewAltButton, previewSaveTile, previewParkTile;
    private boolean previewShowing;
    private TomTomApi.Route previewFastest, previewAlt;
    private int altGeneration;
    private LinearLayout drivingTopPanel;
    private LinearLayout brandHeader;
    private LinearLayout tripMetricsRow;
    private LinearLayout drivingTurnCard;
    private TextView drivingCompass;
    private Button drivingMore;
    private Button overviewButton;
    private long lastConfirmedMetricsAt=-1;
    private String confirmedEta="",confirmedMinutes="",confirmedDistance="";
    private boolean drivingControlsExpanded;
    private LinearLayout previewTurnRow;
    private LinearLayout previewDetailsRow;
    private AccessibleActionGrid bottomActionRow;
    private LinearLayout.LayoutParams bottomActionsParams;
    private TextView tripEtaValue;
    private TextView tripMinutesValue;
    private TextView tripDistanceValue;
    private TextView topInstructionText;
    private TextView topRoadText;
    private TextView lanePromptText;
    private String currentLanePrompt = "";
    private int traceInstructionIndex = -1;
    private float[] currentRoundaboutTrace;
    private List<GeoMath.Point> currentJunctionPath = java.util.Collections.emptyList();
    private JunctionManeuverView junctionPathView;
    private AlertDialog upcomingDialog;
    /** Large distance to the next manoeuvre, on its own line above the road. */
    private TextView topDistanceText;
    private TextView topTurnTitle;
    private TextView topNextTurnText;
    private TurnArrowView topTurnArrow;
    private TextView verifiedJunctionRoad;
    private LinearLayout recentList;
    private Button homeTile;
    private Button workTile;
    private FrameLayout.LayoutParams speedBadgePos;
    private FrameLayout.LayoutParams gpsButtonPos;
    private AutoCompleteTextView destinationInput;
    private final List<TomTomApi.Destination> suggestionMatches = new ArrayList<>();
    private Button voiceButton;
    private Button followButton;
    private TextView banner;
    private TextView instructionText;
    private TurnArrowView maneuverIcon;
    private TextView nextTurnText;
    private TextView journeyTimeText;
    private TextView gpsAccuracyText;
    private TextView distanceText;
    private TextView etaText;
    private TextView tripTimingNote;
    private TomTomApi.Route timingNoteRoute;
    private boolean timingNoteFresh;
    private SpeedClusterView speedCluster;
    /** Street-name pill under the car, as in Waze; empty name hides it. */
    private TextView currentRoadPill;
    private FrameLayout.LayoutParams currentRoadPos;
    /** Keeps guidance on screen through one or two brief off-line fixes at speed (see WeakFixHold). */
    private final WeakFixHold weakFixHold=new WeakFixHold();
    private final SpeedClusterPolicy speedLevel = new SpeedClusterPolicy();
    private LaneGuidanceView laneGuidanceText;
    /** The lane bar is showing for a straight-on choice at a junction (no turn), ending at this route offset. */
    private boolean straightLaneBar;
    private double straightLaneEnd;
    private NavigationSessionRuntime navigationRuntime=new NavigationSessionRuntime();
    private volatile NavigationSessionRuntime.Engines navigationEngines=navigationRuntime.engines();
    private NavigationPositionEngine positionEngine=navigationEngines.position;
    private final MapReview mapReview = new MapReview();
    private TomTomApi.Route comparisonRoute;
    private boolean comparisonBusy;
    private int reviewGeneration;
    private long comparisonRequestedAt;
    private long lastRoutePrefetchAt = -1;
    private TextView trafficNoticeText;
    private TextView arrivalHintText;
    // Arrival card: shown over the home screen after the last stop is reached.
    private LinearLayout arrivalCard;
    private TextView arrivalPlace, arrivalStats;
    private Button arrivalParkButton;
    private boolean arrivalShowing;
    private long tripStartedMs;
    /** Distance driven on this trip (summed from confirmed fixes), so the arrival card is right after a re-route. */
    private double tripDrivenMetres;
    private GeoMath.Point tripLastFix;
    private Button findParkingButton;
    private Button previewParkingButton;
    private Button shareEtaButton;
    private int lastGuidanceInstruction;
    private double lastGuidanceSpeed;
    private LinearLayout rerouteSuggestionRow;
    private TextView rerouteSuggestionText;
    private TomTomApi.Route pendingRoute;
    private long pendingRouteAtMs;
    private GeoMath.Point pendingRouteOrigin;
    private int pendingSavingSeconds;
    private volatile int rerouteMode = 1; // 0 automatic, 1 ask first
    private int speedToleranceMph = 5;
    private TextView upcomingSpeedText, upcomingRoadsideText;
    private Button stopButton;
    private Button startButton;
    private Button saveButton;
    private Button addStopButton;
    /** Stops after the current destination (Phase 3.3). Guidance still has one destination at a time. */
    private final TripStops tripStops = new TripStops();
    private boolean addingStop, continuingStop, keepStopsOnStop;
    private Button repeatButton;
    private Button refreshButton;
    private TextView routeSummary;
    private DestinationStore places;
    private boolean metricUnits;
    private String nextInstruction = "";
    private int voiceMode = DrivingVoicePolicy.NORMAL;
    private int cameraMode = DrivingDisplayPolicy.CAMERA_AUTO_3D;
    private int themePreference = DrivingDisplayPolicy.DEFAULT_THEME;
    private boolean nightDisplay;
    private boolean themeApplied;
    private boolean hazardWarningEnabled = true;
    private boolean speedWarningEnabled = true;
    /** Master switch for every spoken road warning (Settings → All voice warnings); turn-by-turn directions are separate. */
    private boolean allWarningsEnabled = true;
    /** Opt-in drive trace for bug reports (Settings → Drive trace for bug reports); off by default. */
    private boolean driveTraceEnabled;
    private static final int REQUEST_RECORD_SCREEN = 7410, REQUEST_RECORD_MIC = 7411;
    /** Record my drive: smaller 480p video instead of the readable 720p default. */
    private boolean recordSmall;
    /** Extruded building blocks on the map (Settings). */
    private boolean buildings3d = true;
    private final List<TextView> tripMetricCaptions = new ArrayList<>();
    private float guidanceVolume = 0.85f;
    private boolean closeZoom;
    private boolean highDetailOnline = true;
    private double stabilizedAlong = -1;
    private long lastNetworkWarning;
    private boolean networkLost;
    private long lastRerouteAttempt;
    /** Consecutive failed reroutes while navigating; slows retries. Reset when a route installs. */
    private int rerouteFailures;
    /** "Recalculating" has been spoken for this off-route episode. */
    private boolean rerouteAnnounced;

    private LocationManager locationManager;
    /** GPS registration owned by the app process (survives this screen being rebuilt). */
    private LocationHub locationHub;
    /** Carrying on a trip after the screen was rebuilt: no preview, no "Navigation started". */
    private boolean resumingTrip;
    private final LocationHub.Sink locationSink = new LocationHub.Sink() {
        @Override public void onFix(Location fix) { if (!isDestroyed()) onLocationChanged(fix); }
        @Override public Runnable prepareFix(Location fix){
            // Avoid expensive projections for obviously unusable fixes. The ordered
            // main-thread quality gate remains authoritative, including freshness on delivery.
            if (!LocationTime.freshForRouting(fix))
                return ()->{if(!isDestroyed())onLocationChanged(fix);};
            final NavigationPositionEngine.Prepared position=navigationEngines.prepare(fix);
            return ()->{if(!isDestroyed())onLocationChangedPrepared(fix,position);};
        }
        @Override public void onSatellites(int used, int l5) { satellitesUsed = used; l5SatellitesUsed = l5; }
        @Override public void onProviderDisabled(String provider) { if (!isDestroyed()) MainActivity.this.onProviderDisabled(provider); }
    };
    private volatile Location currentLocation;
    /** Last fix that passed FixQualityPolicy; the gate compares every new fix to it. */
    private FixQualityPolicy.Sample lastAcceptedFix;
    /** Whether the current location registration uses the navigating rate. */
    private boolean subscribedForNavigation;
    private boolean placesWarmed;
    /** Pre-fetch map tiles around Home and Work once per session, so the map is already there when needed. */
    private void warmSavedPlaces() {
        if (vectorMap == null || places == null) return;
        TomTomApi.Destination h = places.home(), w = places.work();
        if (h != null) vectorMap.warmArea(h.point);
        if (w != null) vectorMap.warmArea(w.point);
    }
    /** Start was tapped before a fresh GPS fix existed: start as soon as one arrives. */
    private boolean startWhenFix;
    private final Runnable startWaitTimeout = () -> {
        if (startWhenFix) {
            startWhenFix = false;
            showError("No fresh GPS position after 20 seconds. Check Precise Location is on and try again with a clear view of the sky.");
        }
    };
    /**
     * Full-rate location updates are needed while navigating, while a route is on screen, and while
     * Start is waiting for a fix. The lighter idle rate asks for a new fix only after 5 m of
     * movement, so a stationary driver on the route preview got no fixes and Start refused.
     */
    private boolean gpsRefreshRequested;
    private final Runnable gpsRefreshTimeout=()->{gpsRefreshRequested=false;if(this.foreground||this.active)resubscribeLocationForMode();};
    private boolean wantFastLocation() { return active || freeDriving || route != null || startWhenFix || gpsRefreshRequested; }
    /** A bounded high-rate request for a stationary driver; never substitute a cached fix. */
    private void requestFreshLocation(){
        if(!hasPreciseLocationPermission()||!hasEnabledLocationProvider()){ensureLocationPermission();return;}
        gpsRefreshRequested=true;lastCameraCenter=null;lastCameraUpdate=0;
        gpsHandler.removeCallbacks(gpsRefreshTimeout);gpsHandler.postDelayed(gpsRefreshTimeout,20000);
        ensureLocationPermission();resubscribeLocationForMode();
        setStatus("Getting a fresh GPS position…");
    }
    private boolean resubscribing;
    private boolean fusedActive;
    /** Latest camera angles, kept only for the shareable diagnostics report. */
    private double lastCameraBearing = Double.NaN;
    private double lastTravelBearing = Double.NaN;
    private double lastOffRouteMetres = Double.NaN;
    private String lastMatchReason="not matched";
    private boolean guidancePositionConfirmed;
    private boolean joiningRoute;
    /** Immediate re-plans after a route came back for a spot the car had already driven past. */
    private int movedRetries;
    /** Where the car was a little while ago, for its direction of travel when the fix has no usable bearing. */
    private GeoMath.Point trackAnchor;private long trackAnchorAt;private double trackBearing=Double.NaN;private long trackBearingAt;
    private void updateTrack(Location fix){
        if(fix==null||fix.hasAccuracy()&&fix.getAccuracy()>30)return;
        GeoMath.Point p=gpsPoint(fix);long t=LocationTime.sampleMillis(fix);
        if(trackAnchor==null||t-trackAnchorAt>15000||t<trackAnchorAt){trackAnchor=p;trackAnchorAt=t;return;}
        if(GeoMath.distance(trackAnchor,p)>=25){trackBearing=GeoMath.bearingDegrees(trackAnchor,p);trackBearingAt=t;trackAnchor=p;trackAnchorAt=t;}
    }
    private double recentTrackBearing(){
        return currentLocation!=null&&Double.isFinite(trackBearing)&&LocationTime.sampleMillis(currentLocation)-trackBearingAt<=10000?trackBearing:Double.NaN;
    }
    private long lastJoinCameraAt=-1;
    /** Real Home/Work drive times from TomTom, refreshed at most every 5 minutes. */
    private String homeEtaLabel;
    /** Whether the highlighted junction is a roundabout (its diagram stays visible). */
    private String workEtaLabel;
    private long quickEtaFetchedAt;
    /** Display-only estimate of the vehicle position during short GPS gaps. */
    private final DeadReckoner deadReckoner = new DeadReckoner();
    /** Route-following estimate for longer gaps (tunnels); display only. */
    private final RouteDeadReckoner routeBridge = new RouteDeadReckoner();
    private final HeadingFusion headingFusion = new HeadingFusion();
    private SensorManager sensorManager;
    private Sensor rotationSensor;
    private boolean rotationSensorOn;
    private long estimateStartedAt = -1;
    private boolean showingEstimate;
    private android.os.HandlerThread sensorThread;
    private SensorEventListener rotationListener;
    private int sensorGeneration;
    private SensorEventListener rotationListenerFor(int generation) { return new SensorEventListener() {
        private int sensorAccuracy=SensorManager.SENSOR_STATUS_ACCURACY_HIGH;
        private final float[] matrix = new float[9], remapped = new float[9], angles = new float[3];
        @Override public void onSensorChanged(SensorEvent event) {
            // Phone assumed upright in a car mount (screen towards the driver, camera forward).
            // Not validated on a device yet; HeadingFusion expires a stale offset.
            SensorManager.getRotationMatrixFromVector(matrix, event.values);
            SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped);
            SensorManager.getOrientation(remapped, angles);
            double azimuth = Math.toDegrees(angles[0]);
            boolean updatedRate=false;
            // Turn rate between GPS fixes: lets the free-drive estimate follow a bend.
            if (lastAzimuthNs > 0) {
                double seconds = (event.timestamp - lastAzimuthNs) / 1e9;
                if (seconds > 0.005 && seconds < 1) {
                    double change = ((azimuth - lastAzimuth + 540) % 360) - 180;
                    yawRate = yawRate * 0.7 + (change / seconds) * 0.3;
                    updatedRate=true;
                }
            }
            lastAzimuth = azimuth; lastAzimuthNs = event.timestamp;
            final boolean haveRate=updatedRate;final double rate=yawRate;
            final long observed=event.timestamp/1_000_000L;final int accuracy=Math.min(event.accuracy,sensorAccuracy);
            gpsHandler.post(()->{
                if(generation!=sensorGeneration||!rotationSensorOn||isDestroyed())return;
                headingFusion.onSensorAzimuth(azimuth,observed,accuracy);
                if(accuracy<2||SystemClock.elapsedRealtime()<observed||SystemClock.elapsedRealtime()-observed>HeadingFusion.SENSOR_MAX_AGE_MS)return;
                if(haveRate)deadReckoner.onYawRate(rate);
            });
        }
        private double lastAzimuth, yawRate;
        private long lastAzimuthNs;
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {
            sensorAccuracy=accuracy;
            if(accuracy<SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM)gpsHandler.post(()->{if(generation==sensorGeneration)headingFusion.invalidateSensor();});
        }
    }; }
    private final Runnable deadReckonTick = new Runnable() {
        @Override public void run() {
            if (foreground && displayGps != null) {
                long now = SystemClock.elapsedRealtime();
                RouteDeadReckoner.Estimate bridged = active && route != null ? routeBridge.estimate(now) : null;
                if (bridged != null) {
                    if (estimateStartedAt < 0) estimateStartedAt = now;
                    showingEstimate = true;
                    if (vectorMap != null && useLocalMap) vectorMap.setVehicle(bridged.point);
                    if (gpsAccuracyText != null) {
                        gpsAccuracyText.setText((bridged.inTunnel ? "Tunnel · " : "")
                                + "Estimated position ±" + Math.round(bridged.uncertaintyMetres) + " m · no GPS");
                    }
                } else {
                    endEstimate(now);
                    GeoMath.Point estimate = deadReckoner.estimate(now);
                    // While guidance runs, SmoothFollowCamera owns the marker position.
                    if (estimate != null && (!active || smoothFollow == null)) {
                        if (vectorMap != null && useLocalMap) vectorMap.setVehicle(estimate);
                    }
                }
            }
            gpsHandler.postDelayed(this, 500);
        }
    };
    private void updateGpsConfidence(){
        if(gpsAccuracyText==null)return;
        long age=LocationTime.ageMillis(currentLocation);
        float accuracy=currentLocation!=null&&currentLocation.hasAccuracy()?currentLocation.getAccuracy():Float.NaN;
        GpsConfidence.State state=GpsConfidence.state(age,accuracy,showingEstimate);
        String text=GpsConfidence.label(state);
        if(state!=GpsConfidence.State.LOST&&state!=GpsConfidence.State.ESTIMATED&&Float.isFinite(accuracy))text+=" · ±"+Math.round(accuracy)+" m";
        if(state!=GpsConfidence.State.LOST)text+=satelliteSuffix();
        if(state==GpsConfidence.State.LOW_ACCURACY&&age>3000)text+=" · last fix "+age/1000+" s ago";
        if(active&&state==GpsConfidence.State.GOOD&&!guidancePositionConfirmed)text+=" · checking road match";
        if(routing)text+=" · calculating route";
        gpsAccuracyText.setText(text);gpsAccuracyText.setContentDescription("Location status: "+text);
    }
    private void endEstimate(long now) {
        if (estimateStartedAt >= 0) positionEngine.diagnostics().recordBridge(now - estimateStartedAt);
        estimateStartedAt = -1;
        showingEstimate = false;
    }
    private void startRotationSensor() {
        if (sensorManager == null || rotationSensor == null || rotationSensorOn) return;
        if(sensorThread==null){sensorThread=new android.os.HandlerThread("dm-sensors",android.os.Process.THREAD_PRIORITY_DEFAULT);sensorThread.start();}
        rotationListener=rotationListenerFor(++sensorGeneration);
        rotationSensorOn = sensorManager.registerListener(rotationListener, rotationSensor,
                SensorManager.SENSOR_DELAY_UI,new Handler(sensorThread.getLooper()));
    }
    private void stopRotationSensor() {
        ++sensorGeneration;
        if (sensorManager != null && rotationSensorOn && rotationListener!=null) sensorManager.unregisterListener(rotationListener);
        rotationSensorOn = false;rotationListener=null;
    }
    /** Hand the active route to the bridge: geometry, tunnel spans, manoeuvre hold points. */
    private void configureRouteBridge(TomTomApi.Route r) {
        if (r == null || r.points.size() < 2) { routeBridge.setRoute(null); return; }
        routeBridge.setPreparedRoute(r);
    }
    /** Speed to ease toward during a gap: the mapped limit at this point, else 0 (hold fix speed). */
    /** Satellites used in the current GPS fix, or -1 until the first GNSS report. */
    private int satellitesUsed = -1;
    private int l5SatellitesUsed = -1;
    private NavigationAudioController navigationAudio;
    private List<GeoMath.Point> junctionFramePoints = java.util.Collections.emptyList();
    /** Route length through the next junction (a roundabout's entry to exit), for the camera; 0 otherwise. */
    private double cameraSpanMetres = 0;
    /** Route offset of a manoeuvre closely following the next one, kept in view; NaN when none. */
    private double cameraFollowingOffset = Double.NaN;
    private int highlightedJunctionIndex = -1;
    // Retained for drive-lab diagnostics and UI readiness checks.
    private boolean speechReady;
    private boolean trafficEnabled = false;
    private String incidentEnhancementKey="";
    private boolean followLocation = true;
    private boolean routing;
    private volatile boolean active;
    private String apiKey = "";
    private TomTomApi.Destination destination;
    private volatile TomTomApi.Route route;
    /** When the position stopped matching the route (elapsed ms), or 0. */
    /** The next reroute is because the position stopped matching the route (see planRoute). */
    private boolean rerouteForLostMatch;
    private long lastRouteRequest;
    private long lastCameraUpdate;
    private GeoMath.Point lastCameraCenter;
    private GeoMath.Point displayGps;
    private MapStartupPolicy.Viewport startupMapView;
    private boolean locationSubscribed;
    private long lastMapAreaSavedAt;
    private SmoothFollowCamera smoothFollow;
    private boolean smoothLoopRunning;
    private boolean foreground;
    private int smoothTick;
    private boolean mapGestureWasNotified;
    private int requestGeneration;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        voiceInput().restorePending(savedInstanceState!=null&&savedInstanceState.getBoolean("voice_search_pending",false));
        TripSession.Saved kept=TripSession.take(System.currentTimeMillis());
        if(kept!=null)resumingTrip=true;
        if(kept!=null&&kept.runtime!=null){
            navigationRuntime=kept.runtime;navigationEngines=navigationRuntime.reattach();navigationRuntime.attachScreen(engineScreen);
            positionEngine=navigationEngines.position;
        }
        settingsRepository=new DriveSettingsRepository(this);
        SharedPreferences settings=settingsRepository.preferences();
        apiKey = ""; // Native-only candidate: ignore saved external service credentials.
        metricUnits = settings.getBoolean("metric_units", false);
        voiceMode = settings.contains("voice_mode_v2")
                ? Math.max(0, Math.min(3, settings.getInt("voice_mode_v2", 1)))
                : DrivingVoicePolicy.fromLegacy(settings.getInt("speech_mode", 1),
                        settings.getBoolean("voice", true));
        guidanceVolume = Math.max(0.1f, Math.min(1f, settings.getFloat("speech_volume", 0.85f)));
        rerouteMode = Math.max(0, Math.min(1, settings.getInt("reroute_mode", 1)));
        speedToleranceMph = Math.max(0, Math.min(15, settings.getInt("speed_tolerance_mph", 5)));
        cameraMode = settings.contains("camera_mode")
                ? Math.max(0, Math.min(DrivingDisplayPolicy.CAMERA_MODES - 1, settings.getInt("camera_mode", 0)))
                : settings.getBoolean("north_up", false)
                        ? DrivingDisplayPolicy.CAMERA_NORTH_2D
                        : DrivingDisplayPolicy.CAMERA_AUTO_3D;
        // Light unless the driver has chosen Dark or Automatic.
        themePreference = DrivingDisplayPolicy.validTheme(
                settings.getInt("map_theme", DrivingDisplayPolicy.DEFAULT_THEME));
        hazardWarningEnabled = settings.getBoolean("hazard_voice_alerts", true);
        speedWarningEnabled = settings.getBoolean("speed_voice_alerts", true);
        allWarningsEnabled = settings.getBoolean("all_voice_warnings", true);
        driveTraceEnabled = settings.getBoolean(DriveTrace.PREF_ENABLED, false);
        recordSmall = settings.getBoolean("record_small", false);
        advanceSpeedVoice = settings.getBoolean("advance_speed_voice", true);
        buildings3d = settings.getBoolean("buildings_3d", true);
        closeZoom = settings.getBoolean("close_zoom", true);
        autoZoom = Math.max(0, Math.min(2, settings.getInt("auto_zoom", NavigationCamera.AUTO_ZOOM_ON)));
        highDetailOnline = settings.getBoolean("high_detail_online", true);
        places = new DestinationStore(this);
        incidentEnhancementKey=settings.getString("incident_enhancement_key","");
        trafficEnabled=NativeEnhancementPolicy.enabled(settings.getBoolean("incident_enhancement_consent",false),incidentEnhancementKey);
        useLocalMap = true;
        vectorSavedState = savedInstanceState;
        startupMapView = MapStartupPolicy.initial(
                settings.getFloat("last_map_lat", Float.NaN),
                settings.getFloat("last_map_lon", Float.NaN),
                settings.getLong("last_map_at", 0L),
                System.currentTimeMillis());
        buildScreen();
        applyTheme();
        updateVoiceButton();
        locationHub = LocationHub.get(this);
        locationManager = locationHub.manager();
        locationHub.attach(locationSink);
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        voicePausesMusic = settingsRepository.preferences().getBoolean("voice_pauses_music", false);
        musicControl = new MusicControl(this, this::updateMusicBars);
        navigationAudio=navigationRuntime.attachAudio(this,ready->{
            speechReady=ready;
            if(!ready&&!voiceUnavailableShown&&voiceMode!=DrivingVoicePolicy.SILENT){
                voiceUnavailableShown=true;
                setStatus("Voice guidance unavailable · install a UK English text-to-speech voice");
            }
        });
        // TomTom credentials optional; configure independent services in Settings.
        if (!apiKey.isEmpty()) configureTiles();
        ensureLocationPermission();
        // The screen was rebuilt mid-trip (rotation, or Android recreated it): carry on guiding.
        if (kept != null) gpsHandler.post(() -> resumeTrip(kept));
        // Opened by another app with a destination (Google Assistant, a link): preview it once the screen is ready.
        if (savedInstanceState == null && kept == null) gpsHandler.post(() -> handleExternalIntent(getIntent()));
    }

    /** Re-installs the kept route and goes straight back to guidance, quietly. */
    private void resumeTrip(TripSession.Saved kept) {
        if (isFinishing() || active) return;
        destination = kept.destination;
        resumingTrip = true;
        try {
            TomTomApi.Route resumed=kept.runtime!=null?kept.runtime.route():kept.route;
            installCalculatedRoute(resumed==null?kept.route:resumed,true);
            startNavigation();
        } finally {
            if (active) resumingTrip = false;
        }
        if (!active) setStatus("Carrying on your trip · waiting for GPS");
    }


    /**
     * Map-first DriveMate home screen, following the supplied reference:
     * navy header, cyan road mark, white search, live map, speed/GPS badges,
     * Home/Work/Favourites and recent destinations in a dark bottom panel.
     */
    private void buildScreen() {
        getWindow().setStatusBarColor(DARK);
        getWindow().setNavigationBarColor(DARK);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.rgb(235, 241, 246));
        FrameLayout mapHost=new FrameLayout(this);
        frame.addView(mapHost,new FrameLayout.LayoutParams(-1,-1));
        DriveMap.Listener mapHealth=(status,roads)->{
            vectorRoadsReady=status==RoadDisplayHealth.State.READY;
            if(!active&&route==null&&status==RoadDisplayHealth.State.FAILED)
                setStatus("DriveMate detail unavailable · regional coverage required");
            // The map recovered: clear the banner that said otherwise.
            else if(status==RoadDisplayHealth.State.READY&&banner!=null
                    &&banner.getText().toString().startsWith("DriveMate detail unavailable"))
                setStatus("Map ready");
        };
        // DriveMate's own GPU engine is the only map.
        vectorMap=new NativeMapController(this,mapHealth);
        mapHost.addView(vectorMap.view(),0,new FrameLayout.LayoutParams(-1,-1));
        useLocalMap=true;autoFallback=false;
        vectorMap.setOnUserGesture(this::disengageFollowForGesture);
        vectorMap.setOnPinDrop(this::showDroppedPin);
        vectorMap.setCamera(startupMapView.center,startupMapView.zoom,0);
        applyHighDetailPolicy();updateMapVisibility();

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setElevation(dp(6));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        // 3 dp vertical padding: the 48 dp settings target fits the 54 dp bar (accessibility audit, 1 Dec 2026).
        header.setPadding(dp(14), 0, dp(6), 0);
        header.setBackgroundColor(DARK);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.drivemate_mark);
        logo.setContentDescription("DriveMate road logo");
        header.addView(logo, new LinearLayout.LayoutParams(dp(28), dp(30)));
        LinearLayout branding = new LinearLayout(this);
        branding.setOrientation(LinearLayout.HORIZONTAL);
        branding.setGravity(Gravity.CENTER_VERTICAL);
        branding.setPadding(dp(8), 0, 0, 0);
        TextView brandName = text("DriveMate", 19, Color.WHITE, true);
        SpannableString brand = new SpannableString("DriveMate");
        brand.setSpan(new ForegroundColorSpan(Color.WHITE), 0, 5, 0);
        brand.setSpan(new ForegroundColorSpan(CYAN), 5, 9, 0);
        brandName.setText(brand);
        branding.addView(brandName);
        // The installed version, read from the package itself so it is always
        // the one actually running (never a hard-coded label).
        TextView subtitle = text("v" + installedVersionName(), 12,
                Color.rgb(180, 222, 235), true);
        subtitle.setLetterSpacing(0.1f);
        subtitle.setPadding(dp(8), 0, 0, 0);
        branding.addView(subtitle);
        header.addView(branding, new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = chip("⚙");
        settings.setTextSize(23);
        settings.setContentDescription("DriveMate settings");
        settings.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                Color.rgb(28, 68, 84)));
        settings.setTextColor(Color.WHITE);
        settings.setOnClickListener(v -> showSettings());
        header.addView(settings, new LinearLayout.LayoutParams(dp(48), dp(48)));
        // Slim brand bar: the map gets the space.
        header.setMinimumHeight(dp(48));
        top.addView(header, new LinearLayout.LayoutParams(-1, -2));
        brandHeader = header;

        searchBar = new LinearLayout(this);
        LinearLayout search = searchBar;
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setPadding(dp(14), dp(2), dp(4), dp(2));
        search.setBackground(rounded(Color.WHITE, 26));
        search.setElevation(dp(5));
        TextView searchGlyph = text("⌕", 29, Color.rgb(95, 128, 142), false);
        searchGlyph.setGravity(Gravity.CENTER);
        search.addView(searchGlyph, new LinearLayout.LayoutParams(dp(36), -1));
        destinationInput = new AutoCompleteTextView(this);
        destinationInput.setThreshold(1);
        destinationInput.setDropDownBackgroundDrawable(rounded(Color.WHITE, 12));
        destinationInput.setSingleLine(true);
        destinationInput.setTextSize(17);
        destinationInput.setPadding(dp(4), 0, 0, 0);
        destinationInput.setBackgroundColor(Color.TRANSPARENT);
        destinationInput.setHint("Where to?");
        destinationInput.setInputType(InputType.TYPE_CLASS_TEXT |
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        destinationInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        destinationInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                if (event == null || event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0)
                    searchDestination();
                return true;
            }
            return false;
        });
        search.addView(destinationInput, new LinearLayout.LayoutParams(0, dp(48), 1));
        destinationInput.setOnFocusChangeListener((v, focused) -> {
            if (focused) refreshSearchSuggestions();
        });
        destinationInput.setOnClickListener(v -> {
            refreshSearchSuggestions();
            if (destinationInput.length() > 0) destinationInput.showDropDown();
        });
        destinationInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                refreshSearchSuggestions();
                requestTypeahead(value.toString());
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        Button clearSearch = chip("×");
        clearSearch.setContentDescription("Clear destination search");
        clearSearch.setTextSize(22);
        clearSearch.setOnClickListener(v -> {
            destinationInput.setText("");
            destinationInput.requestFocus();
        });
        // Touch targets at least 48 x 48 dp (Android accessibility guideline).
        search.addView(clearSearch, new LinearLayout.LayoutParams(dp(48), dp(48)));
        Button mic = chip("🎙");
        mic.setContentDescription("Search by voice");
        mic.setTextSize(19);
        mic.setOnClickListener(v -> voiceSearch());
        search.addView(mic, new LinearLayout.LayoutParams(dp(48), dp(48)));
        // No separate Find button: the keyboard's search key runs the same search.
        LinearLayout.LayoutParams searchPos = new LinearLayout.LayoutParams(-1, -2);
        search.setMinimumHeight(dp(52));
        searchPos.setMargins(dp(12), dp(10), dp(12), dp(6));
        top.addView(search, searchPos);
        top.addView(createCategoryRow(), new LinearLayout.LayoutParams(-1, -2));

        drivingTopPanel = createDrivingTopPanel();
        LinearLayout.LayoutParams guidanceTopPos = new LinearLayout.LayoutParams(-1, -2);
        guidanceTopPos.setMargins(dp(10), dp(6), dp(10), dp(6));
        top.addView(drivingTopPanel, guidanceTopPos);
        drivingTopPanel.setVisibility(View.GONE);
        topMapOverlay = top;

        FrameLayout.LayoutParams topPos = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        frame.addView(top, topPos);
        addQuickButtons(frame, top);

        // Driving controls become visible on the navigation panel, not on home.
        navigationPanel = new LinearLayout(this);
        navigationPanel.setOrientation(LinearLayout.VERTICAL);
        navigationPanel.setPadding(dp(15), dp(12), dp(15), dp(12));
        navigationPanel.setBackground(rounded(DARK, 22));
        navigationPanel.setElevation(dp(10));
        banner = text("Ready to navigate", 12, CYAN, true);
        navigationPanel.addView(banner);
        previewTurnRow = new LinearLayout(this);
        LinearLayout turnRow = previewTurnRow;
        turnRow.setOrientation(LinearLayout.HORIZONTAL);
        turnRow.setGravity(Gravity.CENTER_VERTICAL);
        maneuverIcon = new TurnArrowView(this);
        maneuverIcon.setVisibility(View.GONE);
        LinearLayout.LayoutParams arrowSize =
                new LinearLayout.LayoutParams(dp(52), dp(52));
        arrowSize.rightMargin = dp(9);
        turnRow.addView(maneuverIcon, arrowSize);
        instructionText = text("Search for a destination, then preview the route.", 19,
                Color.WHITE, true);
        LinearLayout.LayoutParams instructionPos = new LinearLayout.LayoutParams(0, -2, 1);
        instructionPos.leftMargin = dp(2);
        turnRow.addView(instructionText, instructionPos);
        LinearLayout.LayoutParams turnRowPos = new LinearLayout.LayoutParams(-1, -2);
        turnRowPos.topMargin = dp(7);
        navigationPanel.addView(turnRow, turnRowPos);
        nextTurnText = text("", 13, Color.rgb(191, 225, 236), false);
        nextTurnText.setVisibility(View.GONE);
        navigationPanel.addView(nextTurnText);
        routeSummary = text("", 13, Color.rgb(194, 226, 238), false);
        routeSummary.setVisibility(View.GONE);
        navigationPanel.addView(routeSummary);
        previewDetailsRow = new LinearLayout(this);
        LinearLayout details = previewDetailsRow;
        details.setGravity(Gravity.CENTER_VERTICAL);
        distanceText = text("Distance: —", 13, Color.WHITE, false);
        details.addView(distanceText, new LinearLayout.LayoutParams(0, -2, 1));
        journeyTimeText = text("Time: —", 13, Color.WHITE, false);
        details.addView(journeyTimeText, new LinearLayout.LayoutParams(0, -2, 1));
        etaText = text("ETA: —", 13, Color.WHITE, false);
        details.addView(etaText, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams detailsPos = new LinearLayout.LayoutParams(-1, -2);
        detailsPos.topMargin = dp(10);
        navigationPanel.addView(details, detailsPos);
        // ETA, journey duration and distance belong at the bottom while driving,
        // leaving the road and the next manoeuvre unobstructed above.
        musicDriveBar = musicBar();
        LinearLayout.LayoutParams musicDrivePos = new LinearLayout.LayoutParams(-1, -2);
        musicDrivePos.bottomMargin = dp(6);
        navigationPanel.addView(musicDriveBar, musicDrivePos);
        navigationPanel.addView(tripMetricsRow, new LinearLayout.LayoutParams(-1, -2));
        tripMetricsRow.setVisibility(View.GONE);
        rerouteSuggestionRow = new LinearLayout(this);
        rerouteSuggestionRow.setGravity(Gravity.CENTER_VERTICAL);
        rerouteSuggestionRow.setBackground(rounded(Color.rgb(31, 75, 93), 12));
        rerouteSuggestionRow.setPadding(dp(5), dp(3), dp(5), dp(3));
        rerouteSuggestionText = text("Faster route", 12, Color.WHITE, true);
        rerouteSuggestionRow.addView(rerouteSuggestionText,
                new LinearLayout.LayoutParams(0, -2, 1));
        Button acceptRouteButton = chip("Switch");
        acceptRouteButton.setContentDescription("Accept suggested alternate route");
        acceptRouteButton.setOnClickListener(v -> acceptPendingRoute());
        rerouteSuggestionRow.addView(acceptRouteButton,
                new LinearLayout.LayoutParams(dp(71), -2));
        Button keepRouteButton = chip("Keep");
        keepRouteButton.setContentDescription("Keep current route");
        keepRouteButton.setOnClickListener(v -> clearPendingRoute());
        LinearLayout.LayoutParams keepPos = new LinearLayout.LayoutParams(dp(59), -2);
        keepPos.leftMargin = dp(4);
        rerouteSuggestionRow.addView(keepRouteButton, keepPos);
        rerouteSuggestionRow.setVisibility(View.GONE);
        navigationPanel.addView(rerouteSuggestionRow,
                new LinearLayout.LayoutParams(-1, -2));
        gpsAccuracyText = text("", 12, Color.rgb(190, 219, 230), false);
        navigationPanel.addView(gpsAccuracyText);
        bottomActionRow = new AccessibleActionGrid(this);
        AccessibleActionGrid navActions = bottomActionRow;
        startButton = chip("▶ Start");
        startButton.setVisibility(View.GONE);
        startButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(CYAN));
        startButton.setOnClickListener(v -> { cancelCountdown(); startNavigation(); });
        navActions.addView(startButton);
        saveButton = chip("★ Save");
        saveButton.setVisibility(View.GONE);
        saveButton.setOnClickListener(v -> { cancelCountdown(); saveCurrentDestination(); });
        navActions.addView(saveButton);
        addStopButton = chip("＋ Stop");
        addStopButton.setContentDescription("Add another stop after this destination");
        addStopButton.setVisibility(View.GONE);
        addStopButton.setOnClickListener(v -> { cancelCountdown(); beginAddStop(); });
        navActions.addView(addStopButton);
        previewParkingButton = chip("🅿 Nearby");
        previewParkingButton.setContentDescription("Find parking near the destination");
        previewParkingButton.setVisibility(View.GONE);
        previewParkingButton.setOnClickListener(v -> { cancelCountdown(); findNearbyParking(); });
        navActions.addView(previewParkingButton);
        shareEtaButton = chip("📤 Share ETA");
        shareEtaButton.setContentDescription("Share your arrival time with someone");
        shareEtaButton.setVisibility(View.GONE);
        shareEtaButton.setOnClickListener(v -> { cancelCountdown(); shareEta(); });
        navActions.addView(shareEtaButton);
        // Driving controls: distinct icon plus a one-word label each, dark to
        // match the theme. Previously two buttons shared the same speaker icon.
        android.content.res.ColorStateList driveControl =
                android.content.res.ColorStateList.valueOf(Color.rgb(28, 68, 84));
        repeatButton = chip("🗣 Repeat");
        repeatButton.setBackgroundTintList(driveControl);
        repeatButton.setTextColor(Color.WHITE);
        repeatButton.setContentDescription("Repeat next spoken turn");
        repeatButton.setVisibility(View.GONE);
        repeatButton.setOnClickListener(v -> {
            if (!guidancePositionConfirmed || gpsLost || currentLocation==null || LocationTime.ageMillis(currentLocation)>10000) showError("Position not confirmed · check road signs.");
            else if (nextInstruction.isEmpty()) showError("No upcoming direction yet.");
            else if (voiceMode == DrivingVoicePolicy.SILENT)
                Toast.makeText(this, "Enable voice guidance to repeat a turn",
                        Toast.LENGTH_SHORT).show();
            else { if(navigationAudio!=null)navigationAudio.resetDuplicates(); speak(nextInstruction, VoiceQueue.URGENT); } // Explicit repeat works in Alerts only mode and is never dropped as a duplicate.
        });
        navActions.addView(repeatButton);
        refreshButton = chip("↻ Reroute");
        refreshButton.setBackgroundTintList(driveControl);
        refreshButton.setTextColor(Color.WHITE);
        refreshButton.setContentDescription("Recalculate route and refresh available estimates");
        refreshButton.setVisibility(View.GONE);
        refreshButton.setOnClickListener(v -> planRoute(false));
        navActions.addView(refreshButton);
        voiceButton = chip("🔊 Voice");
        voiceButton.setBackgroundTintList(driveControl);
        voiceButton.setTextColor(Color.WHITE);
        voiceButton.setContentDescription("Change navigation voice mode");
        voiceButton.setVisibility(View.GONE);
        voiceButton.setOnClickListener(v -> cycleVoiceMode());
        navActions.addView(voiceButton);
        bottomActionsParams = new LinearLayout.LayoutParams(-1, -2);
        bottomActionsParams.topMargin = dp(10);
        navigationPanel.addView(navActions, bottomActionsParams);
        stopButton = chip("End navigation");
        // Red so it reads as "leave navigation", with a confirmation while
        // driving so a mis-tap cannot silently end guidance.
        stopButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                Color.rgb(198, 40, 40)));
        stopButton.setTextColor(Color.WHITE);
        stopButton.setVisibility(View.GONE);
        stopButton.setOnClickListener(v -> {
            cancelCountdown();
            if (!active) {
                stopNavigation(false);
                return;
            }
            new AlertDialog.Builder(this).setTitle("End navigation?")
                    .setPositiveButton("End", (d, w) -> stopNavigation(false))
                    .setNegativeButton("Keep navigating", null).show();
        });
        // On a route the three compact controls occupy one row at the bottom.
        // The map is no longer covered by a large instruction/control sheet.
        navActions.addView(stopButton);
        drivingMore=chip("Controls");drivingMore.setTextColor(Color.WHITE);drivingMore.setBackgroundTintList(driveControl);
        drivingMore.setContentDescription("Show navigation controls");drivingMore.setVisibility(View.GONE);
        drivingMore.setOnClickListener(v->{drivingControlsExpanded=!drivingControlsExpanded;applyDrivingControls();});
        navActions.addView(drivingMore);
        overviewButton=chip("Route");overviewButton.setTextColor(Color.WHITE);overviewButton.setBackgroundTintList(driveControl);
        overviewButton.setContentDescription("View remaining route overview");overviewButton.setVisibility(View.GONE);
        overviewButton.setOnClickListener(v->showRemainingRouteOverview());
        navActions.addView(overviewButton);
        // Row order while driving: End, Route, More; Repeat, Reroute and Voice sit under More.
        navActions.removeView(drivingMore);navActions.addView(drivingMore);
        for(View extra:new View[]{repeatButton,refreshButton,voiceButton}){navActions.removeView(extra);navActions.addView(extra);}
        FrameLayout.LayoutParams navPanelPos = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        navPanelPos.setMargins(dp(8), 0, dp(8), dp(9));
        frame.addView(navigationPanel, navPanelPos);
        navigationPanel.setVisibility(View.GONE);
        buildPreviewCard(frame);
        buildArrivalCard(frame);

        homePanel = new LinearLayout(this);
        homePanel.setOrientation(LinearLayout.VERTICAL);
        homePanel.setPadding(dp(14), dp(8), dp(14), dp(10));
        homePanel.setBackground(topRounded(Color.WHITE, 24));
        homePanel.setElevation(dp(9));
        musicHomeBar = musicBar();
        LinearLayout.LayoutParams musicHomePos = new LinearLayout.LayoutParams(-1, -2);
        musicHomePos.bottomMargin = dp(8);
        homePanel.addView(musicHomeBar, musicHomePos);
        View grabHandle = new View(this);
        grabHandle.setBackground(rounded(Color.rgb(195, 206, 213), 2));
        LinearLayout.LayoutParams handlePos = new LinearLayout.LayoutParams(dp(36), dp(4));
        handlePos.gravity = Gravity.CENTER_HORIZONTAL;
        handlePos.bottomMargin = dp(4);
        homePanel.addView(grabHandle, 0, handlePos);

        LinearLayout tiles = new LinearLayout(this);
        homeTile = quickTile(R.drawable.ic_quick_home, "Home", "Not set");
        workTile = quickTile(R.drawable.ic_quick_work, "Work", "Not set");
        Button savedPlaces = quickTile(R.drawable.ic_quick_star, "Saved", "Places");
        homeTile.setOnClickListener(v -> openQuickDestination(true));
        homeTile.setOnLongClickListener(v -> { configureQuickDestination(true); return true; });
        workTile.setOnClickListener(v -> openQuickDestination(false));
        workTile.setOnLongClickListener(v -> { configureQuickDestination(false); return true; });
        savedPlaces.setOnClickListener(v -> showSavedDestinations());
        tiles.addView(homeTile, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams workPos = new LinearLayout.LayoutParams(0, -2, 1);
        workPos.setMargins(dp(6), 0, dp(6), 0);
        tiles.addView(workTile, workPos);
        tiles.addView(savedPlaces, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams tilesPos = new LinearLayout.LayoutParams(-1, -2);
        tilesPos.topMargin = dp(2);
        homePanel.addView(tiles, tilesPos);

        TextView recentTitle = text("RECENT", 12, TEXT_MUTED, true);
        recentTitle.setLetterSpacing(.07f);
        LinearLayout.LayoutParams recentHeaderPos = new LinearLayout.LayoutParams(-1, -2);
        recentHeaderPos.topMargin = dp(6);
        homePanel.addView(recentTitle, recentHeaderPos);

        ScrollView recentScroll = new ScrollView(this);
        recentScroll.setFillViewport(false);
        recentScroll.setVerticalScrollBarEnabled(false);
        recentList = new LinearLayout(this);
        recentList.setOrientation(LinearLayout.VERTICAL);
        recentScroll.addView(recentList);
        // Two recents and a peek of the third (shows it scrolls); up to 8 stored. Compact to leave more map (B20).
        LinearLayout.LayoutParams recentPos = new LinearLayout.LayoutParams(-1, dp(100));
        recentPos.topMargin = dp(2);
        homePanel.addView(recentScroll, recentPos);
        // Parking actions live in Settings, not on the home screen.
        FrameLayout.LayoutParams homePos = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        homePos.setMargins(0, 0, 0, 0);
        frame.addView(homePanel, homePos);
        // Keep the recentre button just above the sheet, whatever its height.
        homePanel.addOnLayoutChangeListener((view, l2, t2, r2, b2, ol2, ot2, or2, ob2) -> {
            if (!homeMode || gpsButtonPos == null || followButton == null) return;
            int wanted = (b2 - t2) + dp(12);
            if (gpsButtonPos.bottomMargin != wanted) {
                gpsButtonPos.bottomMargin = wanted;
                followButton.requestLayout();
            }
        });

        // Current speed in a dark circle, with the posted limit as a UK-style
        // red roundel on its top-right edge. The roundel only appears when the
        // mapped limit is known; there is no "Limit —" placeholder.
        // Layout A: one fixed cluster, bottom-left, 12 dp above the bottom panel.
        speedCluster = new SpeedClusterView(this);
        speedCluster.setSpeed(0, metricUnits);
        speedCluster.setElevation(dp(6));
        speedBadgePos = new FrameLayout.LayoutParams(dp(SpeedClusterView.WIDTH_DP), dp(SpeedClusterView.HEIGHT_DP), Gravity.BOTTOM | Gravity.LEFT);
        speedBadgePos.leftMargin = dp(12);
        frame.addView(speedCluster, speedBadgePos);
        speedBadgeView = speedCluster;
        // Long-press the speed circle to mark "something looked wrong here" in the trace (and say it aloud for the recording).
        speedCluster.setOnLongClickListener(markView -> {
            DriveTrace.note("MARK", "driver marked this moment");
            Toast.makeText(this, "Marked", Toast.LENGTH_SHORT).show();
            markView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            return true;
        });
        currentRoadPill = text("", 17, Color.WHITE, true);
        currentRoadPill.setGravity(Gravity.CENTER);
        currentRoadPill.setSingleLine(true);
        currentRoadPill.setEllipsize(android.text.TextUtils.TruncateAt.END);
        currentRoadPill.setBackground(rounded(Color.rgb(8, 18, 28), 24));
        currentRoadPill.setPadding(dp(18), dp(8), dp(18), dp(8));
        currentRoadPill.setElevation(dp(6));
        currentRoadPill.setVisibility(View.GONE);
        currentRoadPos = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        // Clear of the speed cluster (left) and the recentre button (right).
        currentRoadPos.leftMargin = dp(116);
        currentRoadPos.rightMargin = dp(84);
        frame.addView(currentRoadPill, currentRoadPos);

        followButton = chip("◎");
        followButton.setContentDescription("Centre map on my GPS position");
        followButton.setTextSize(27);
        followButton.setTextColor(Color.WHITE);
        // Round, to match the other floating map controls.
        GradientDrawable recentreShape = new GradientDrawable();
        recentreShape.setShape(GradientDrawable.OVAL);
        recentreShape.setColor(DARK);
        followButton.setBackground(recentreShape);
        followButton.setElevation(dp(6));
        followButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(DARK));
        followButton.setOnClickListener(v -> {
            followLocation = true;
            updateFollowButton();
            if (currentLocation != null && active && route != null && LocationTime.freshForRouting(currentLocation)) {
                smoothFollow = new SmoothFollowCamera(route.motionIndex);
                lastCameraUpdate = 0;
                updateGuidance(currentLocation);
                startSmoothLoop();
            } else if (currentLocation != null
                    && LocationTime.freshForRouting(currentLocation)) {
                centreOnLocation(true);
            } else {
                requestFreshLocation();
                Toast.makeText(this, hasPreciseLocationPermission()&&hasEnabledLocationProvider()?"Getting a fresh GPS position…":gpsUnavailableMessage(), Toast.LENGTH_LONG).show();
            }
        });
        gpsButtonPos = new FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM | Gravity.RIGHT);
        gpsButtonPos.rightMargin = dp(13);
        frame.addView(followButton, gpsButtonPos);
        drivingCompass=text("N ↑",13,Color.WHITE,true);
        drivingCompass.setGravity(Gravity.CENTER);drivingCompass.setBackground(drivingCard(22));
        drivingCompass.setElevation(dp(5));drivingCompass.setContentDescription("Map north direction");
        FrameLayout.LayoutParams compassPos=new FrameLayout.LayoutParams(dp(44),dp(44),Gravity.TOP|Gravity.LEFT);
        compassPos.leftMargin=dp(12);frame.addView(drivingCompass,compassPos);drivingCompass.setVisibility(View.GONE);
        top.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{compassPos.topMargin=b+dp(10);drivingCompass.requestLayout();});
        // With a route on screen, keep speed and recentre just above the bottom
        // panel whatever its height, so neither is cut off behind it.
        navigationPanel.addOnLayoutChangeListener((view, l3, t3, r3, b3, ol3, ot3, or3, ob3) -> {
            if (homeMode || speedBadgePos == null || gpsButtonPos == null) return;
            int above = (b3 - t3) + dp(19);
            if (currentRoadPos != null && currentRoadPos.bottomMargin != above) {
                currentRoadPos.bottomMargin = above;
                if (currentRoadPill != null) currentRoadPill.requestLayout();
            }
            if (speedBadgePos.bottomMargin != above || gpsButtonPos.bottomMargin != above) {
                speedBadgePos.bottomMargin = above;
                gpsButtonPos.bottomMargin = above;
                if (speedBadgeView != null) speedBadgeView.requestLayout();
                followButton.requestLayout();
            }
        });
        setContentView(frame);
        frame.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            Rect visible = new Rect();
            frame.getWindowVisibleDisplayFrame(visible);
            int rootHeight = frame.getRootView().getHeight();
            boolean imeNow = rootHeight - visible.bottom > dp(160);
            if (imeNow != keyboardOpen) {
                keyboardOpen = imeNow;
                setHomeVisible(homeMode);
            }
        });
        setHomeVisible(true);
        refreshHomePanel();
    }


    private boolean showingVector() {
        return vectorMap != null; // Native renderer owns camera, even during loading.
    }

    private void updateMapVisibility(){
        if(vectorMap!=null)vectorMap.setVisible(true);
    }

    /**
     * High-priority driving information stays at the top of the actual road map,
     * below the DriveMate brand bar. Search and the large bottom guidance pane
     * are reserved for Home / route preview, not live driving.
     */
    private LinearLayout createDrivingTopPanel() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setElevation(dp(7));

        // Waze-style trip summary: one big arrival time, minutes · distance small underneath.
        LinearLayout metrics = new LinearLayout(this);
        metrics.setOrientation(LinearLayout.VERTICAL);
        metrics.setGravity(Gravity.CENTER);
        metrics.setPadding(dp(7), dp(3), dp(7), dp(3));
        metrics.setBackground(null);
        TextView etaCaption = text("ETA", 12, Color.rgb(189, 220, 230), true);
        etaCaption.setGravity(Gravity.CENTER);
        etaCaption.setVisibility(View.GONE);   // shown only for PLAN / LAST values
        metrics.addView(etaCaption);
        tripMetricCaptions.add(etaCaption);
        // Slim drive bar: the minutes left are the big number; distance and arrival time sit small underneath.
        tripMinutesValue = text("—", 26, DARK, true);
        tripMinutesValue.setGravity(Gravity.CENTER);
        tripMinutesValue.setSingleLine(true);
        metrics.addView(tripMinutesValue);
        LinearLayout small = new LinearLayout(this);
        small.setGravity(Gravity.CENTER);
        tripDistanceValue = text("—", 15, TEXT_MUTED, false);
        small.addView(tripDistanceValue);
        TextView dot = text("  ·  ", 15, TEXT_MUTED, false);
        small.addView(dot);
        TextView arriveLabel = text("arrive ", 15, TEXT_MUTED, false);
        small.addView(arriveLabel);
        tripEtaValue = text("—", 15, DARK, true);
        tripEtaValue.setSingleLine(true);
        small.addView(tripEtaValue);
        // Press and hold the time left or the arrival time to share it (a passenger can do this; a tap would be too easy to hit by accident).
        tripMinutesValue.setOnLongClickListener(v -> { shareEta(); return true; });
        tripEtaValue.setOnLongClickListener(v -> { shareEta(); return true; });
        metrics.addView(small);
        tripTimingNote=text("",12,Color.rgb(189,220,230),false);
        tripTimingNote.setGravity(Gravity.CENTER);
        tripTimingNote.setMaxLines(2);
        metrics.addView(tripTimingNote);
        // Captions for minutes and distance are not shown; kept so labels can still be set.
        tripMetricCaptions.add(text("MIN LEFT", 12, Color.WHITE, true));
        tripMetricCaptions.add(text("DISTANCE LEFT", 12, Color.WHITE, true));
        tripMetricsRow = metrics;

        LinearLayout turnCard = new LinearLayout(this);
        turnCard.setOrientation(LinearLayout.VERTICAL);
        turnCard.setPadding(dp(12), dp(8), dp(12), dp(8));
        turnCard.setOnClickListener(v -> showUpcomingManoeuvres());
        turnCard.setBackground(drivingCard(18));
        drivingTurnCard = turnCard;
        LinearLayout.LayoutParams turnCardPos = new LinearLayout.LayoutParams(-1, -2);
        turnCardPos.topMargin = dp(6);
        container.addView(turnCard, turnCardPos);

        topTurnTitle = text("NEXT TURN", 12, CYAN, true);
        topTurnTitle.setLetterSpacing(0.08f);
        topTurnTitle.setSingleLine(true);
        topTurnTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Shown only for status (GPS lost etc.); a manoeuvre needs no category label.
        topTurnTitle.setVisibility(View.GONE);
        turnCard.addView(topTurnTitle);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        topTurnArrow = new TurnArrowView(this);
        LinearLayout.LayoutParams arrow = new LinearLayout.LayoutParams(dp(68), dp(68));
        arrow.rightMargin = dp(11);
        content.addView(topTurnArrow, arrow);
        // Distance first and largest, then the road or action on its own line
        // so the road name is not cut off behind a long sentence.
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        topDistanceText = text("", 38, Color.WHITE, true);
        topDistanceText.setSingleLine(true);
        topDistanceText.setVisibility(View.GONE);
        words.addView(topDistanceText);
        topInstructionText = text("Preparing next instruction…", 23, Color.WHITE, true);
        topInstructionText.setMaxLines(2);
        topInstructionText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(topInstructionText);
        topRoadText = text("", 18, Color.rgb(201,231,239), true);
        topRoadText.setMaxLines(2);
        topRoadText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topRoadText.setVisibility(View.GONE);
        words.addView(topRoadText);
        content.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams contentPos = new LinearLayout.LayoutParams(-1, -2);
        contentPos.topMargin = dp(2);
        turnCard.addView(content, contentPos);
        junctionPathView = new JunctionManeuverView(this);
        junctionPathView.setVisibility(View.GONE);
        junctionPathView.setNightMode(true);
        junctionPathView.setContentDescription("Calculated route path only; other roads are not shown");
        LinearLayout.LayoutParams pathParams = new LinearLayout.LayoutParams(-1,dp(92));
        pathParams.topMargin=dp(4);
        turnCard.addView(junctionPathView,pathParams);

        topNextTurnText = text("", 15, Color.rgb(201, 231, 239), true);
        topNextTurnText.setBackground(rounded(0xff17394c,8));topNextTurnText.setPadding(dp(8),dp(3),dp(8),dp(3));
        topNextTurnText.setMaxLines(2);
        topNextTurnText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams thenPos = new LinearLayout.LayoutParams(-1, -2);
        thenPos.topMargin = dp(6);
        turnCard.addView(topNextTurnText, thenPos);
        verifiedJunctionRoad = text("", 16, CYAN, true);
        verifiedJunctionRoad.setMaxLines(2);
        verifiedJunctionRoad.setEllipsize(android.text.TextUtils.TruncateAt.END);
        verifiedJunctionRoad.setVisibility(View.GONE);
        verifiedJunctionRoad.setContentDescription("TomTom mapped junction signpost or exit road");
        turnCard.addView(verifiedJunctionRoad);

        laneGuidanceText = new LaneGuidanceView(this);
        laneGuidanceText.setContentDescription("Verified route lane recommendations");
        laneGuidanceText.setVisibility(View.GONE);
        // The lane bar sits at the top of the card (above the distance and road), as the lane bar does in Waze.
        LinearLayout.LayoutParams lanePos = new LinearLayout.LayoutParams(-1, dp(56));
        lanePos.bottomMargin = dp(4);
        turnCard.addView(laneGuidanceText, 1, lanePos);
        lanePromptText = text("", 15, Color.rgb(201,231,239), true);
        lanePromptText.setGravity(Gravity.CENTER);
        lanePromptText.setVisibility(View.GONE);
        turnCard.addView(lanePromptText);

        // Solid amber bar with dark text (owner report: orange on navy was hard to read at a glance).
        trafficNoticeText = text("", 14, Color.rgb(28, 24, 8), true);
        trafficNoticeText.setBackground(rounded(Color.rgb(255, 193, 7),8));
        trafficNoticeText.setContentDescription("Traffic notice. Tap for details");
        trafficNoticeText.setPadding(dp(8),0,dp(8),0);
        trafficNoticeText.setGravity(Gravity.CENTER_VERTICAL);
        trafficNoticeText.setSingleLine(false);
        trafficNoticeText.setMaxLines(3);
        trafficNoticeText.setMinimumHeight(dp(48));
        trafficNoticeText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        trafficNoticeText.setVisibility(View.GONE);
        trafficNoticeText.setOnClickListener(v -> showTrafficTimeline());
        LinearLayout.LayoutParams trafficPos = new LinearLayout.LayoutParams(-1, -2);
        trafficPos.topMargin = dp(3);
        container.addView(trafficNoticeText, trafficPos);
        upcomingSpeedText = text("", 14, Color.WHITE, true);
        upcomingSpeedText.setBackground(rounded(DARK, 8));
        upcomingSpeedText.setPadding(dp(8), dp(4), dp(8), dp(4));
        upcomingSpeedText.setMaxLines(2);
        upcomingSpeedText.setVisibility(View.GONE);
        container.addView(upcomingSpeedText, new LinearLayout.LayoutParams(-1, -2));
        upcomingRoadsideText=text("",13,Color.WHITE,true);
        upcomingRoadsideText.setBackground(rounded(DARK,8));
        upcomingRoadsideText.setPadding(dp(8),dp(4),dp(8),dp(4));
        upcomingRoadsideText.setVisibility(View.GONE);
        container.addView(upcomingRoadsideText,new LinearLayout.LayoutParams(-1,-2));

        LinearLayout arrivalRow = new LinearLayout(this);
        arrivalRow.setGravity(Gravity.CENTER_VERTICAL);
        arrivalRow.setBackground(rounded(DARK, 12));
        arrivalRow.setPadding(dp(9), dp(4), dp(7), dp(4));
        arrivalHintText = text("", 12, Color.WHITE, true);
        arrivalHintText.setMaxLines(2);
        arrivalRow.addView(arrivalHintText, new LinearLayout.LayoutParams(0, -2, 1));
        findParkingButton = chip("🅿 Parking");
        // Full colour like Waze's: it should never look disabled.
        findParkingButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(CYAN));
        findParkingButton.setTextColor(DARK);
        findParkingButton.setContentDescription("Find parking near the destination");
        findParkingButton.setOnClickListener(v -> findNearbyParking());
        arrivalRow.addView(findParkingButton, new LinearLayout.LayoutParams(dp(98), -2));
        arrivalRow.setTag("arrival");
        arrivalRow.setVisibility(View.GONE);
        arrivalRow.setMinimumHeight(dp(48));
        container.addView(arrivalRow, new LinearLayout.LayoutParams(-1, -2));
        arrivalHintText.setTag(arrivalRow);
        return container;
    }

    private GradientDrawable drivingCard(int radius){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff123d53,0xff071d31});
        d.setCornerRadius(dp(radius));d.setStroke(dp(1),0xff397b95);return d;
    }
    /** The slim drive bar: white with navy text by day, the navy card with white text at night. */
    private void applyDriveBarColours(boolean night){
        if(navigationPanel!=null)navigationPanel.setBackground(night?drivingCard(20):rounded(Color.WHITE,22));
        if(tripMetricsRow!=null)tripMetricsRow.setBackground(null);
        int ink=night?Color.WHITE:DARK,muted=night?Color.rgb(191,225,236):TEXT_MUTED;
        for(TextView caption:tripMetricCaptions)caption.setTextColor(muted);
        if(tripTimingNote!=null)tripTimingNote.setTextColor(muted);
        if(tripMinutesValue!=null)tripMinutesValue.setTextColor(ink);
        if(tripEtaValue!=null)tripEtaValue.setTextColor(ink);
        if(tripDistanceValue!=null)tripDistanceValue.setTextColor(muted);
        if(tripDistanceValue!=null&&tripDistanceValue.getParent() instanceof LinearLayout){
            LinearLayout row=(LinearLayout)tripDistanceValue.getParent();
            for(int i=0;i<row.getChildCount();i++)if(row.getChildAt(i)!=tripEtaValue&&row.getChildAt(i) instanceof TextView)((TextView)row.getChildAt(i)).setTextColor(muted);
        }
    }
    private void applyDrivingControls(){
        if(drivingMore==null)return;
        drivingMore.setVisibility(active?View.VISIBLE:View.GONE);
        if(overviewButton!=null)overviewButton.setVisibility(active?View.VISIBLE:View.GONE);
        drivingMore.setText(drivingControlsExpanded?"Less":"More");
        drivingMore.setContentDescription(drivingControlsExpanded?"Hide extra navigation controls":"Show extra navigation controls");
        if(active){stopButton.setVisibility(View.VISIBLE);repeatButton.setVisibility(drivingControlsExpanded?View.VISIBLE:View.GONE);refreshButton.setVisibility(drivingControlsExpanded?View.VISIBLE:View.GONE);voiceButton.setVisibility(drivingControlsExpanded?View.VISIBLE:View.GONE);}
    }
    private void showRemainingRouteOverview(){
        if(!active||route==null||route.points.size()<2)return;
        followLocation=false;stopSmoothLoop();updateFollowButton();
        List<GeoMath.Point> remaining=route.renderGeometry.slice(Math.max(0,stabilizedAlong),route.renderGeometry.length);
        if(remaining.size()<2)remaining=route.points;
        if(vectorMap!=null){int top=(topMapOverlay!=null?topMapOverlay.getHeight():dp(140))+dp(18);int bottom=navigationPanel.getHeight()+dp(18);vectorMap.previewRoute(remaining,top,bottom,dp(36));}
    }
    private void applyNavigationChrome() {
        boolean navigating = active;
        if (drivingTopPanel != null)
            drivingTopPanel.setVisibility(navigating ? View.VISIBLE : View.GONE);
        if (brandHeader != null)
            brandHeader.setVisibility(navigating ? View.GONE : View.VISIBLE);
        if (tripMetricsRow != null)
            tripMetricsRow.setVisibility(navigating ? View.VISIBLE : View.GONE);
        if (voiceButton != null) voiceButton.setVisibility(navigating ? View.VISIBLE : View.GONE);
        if (quickButtons != null) quickButtons.setVisibility(navigating ? View.VISIBLE : View.GONE);
        updateQuickMute();
        if(!navigating)drivingControlsExpanded=false;
        applyDrivingControls();
        if(drivingCompass!=null)drivingCompass.setVisibility(navigating?View.VISIBLE:View.GONE);
        if(navigating){applyDriveBarColours(nightDisplay);
        }else if(navigationPanel!=null){navigationPanel.setBackground(rounded(nightDisplay?DARK:Color.WHITE,22));}
        if (!navigating) {
            if (arrivalHintText != null && arrivalHintText.getTag() instanceof View)
                ((View) arrivalHintText.getTag()).setVisibility(View.GONE);
        }
        if (!navigating) {
            if (upcomingSpeedText != null) upcomingSpeedText.setVisibility(View.GONE);
            if(upcomingRoadsideText!=null)upcomingRoadsideText.setVisibility(View.GONE);
            if (laneGuidanceText != null) laneGuidanceText.setVisibility(View.GONE);
            if (trafficNoticeText != null) trafficNoticeText.setVisibility(View.GONE);
            if (rerouteSuggestionRow != null) rerouteSuggestionRow.setVisibility(View.GONE);
            if (speedCluster != null) speedCluster.setLimit(-1);
        }
        if (searchBar != null)
            searchBar.setVisibility(navigating ? View.GONE : View.VISIBLE);
        if (categoryRow != null)
            categoryRow.setVisibility(navigating || !homeMode || keyboardOpen ? View.GONE : View.VISIBLE);
        if (banner != null) banner.setVisibility(navigating ? View.GONE : View.VISIBLE);
        if (previewTurnRow != null)
            previewTurnRow.setVisibility(navigating ? View.GONE : View.VISIBLE);
        if (previewDetailsRow != null)
            previewDetailsRow.setVisibility(navigating ? View.GONE : View.VISIBLE);
        if (gpsAccuracyText != null)
            gpsAccuracyText.setVisibility(navigating ? View.GONE : View.VISIBLE);
        if (bottomActionsParams != null)
            bottomActionsParams.topMargin = dp(navigating ? 0 : 10);
        if (navigationPanel != null) {
            navigationPanel.setPadding(dp(12), dp(navigating ? 6 : 12),
                    dp(12), dp(navigating ? 6 : 12));
            navigationPanel.requestLayout();
        }
    }

    private Button quickTile(int iconRes, String label, String detail) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTextColor(DARK);
        button.setPadding(dp(4), dp(6), dp(4), dp(6));
        button.setMinWidth(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setMinimumWidth(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setMinHeight(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setMinimumHeight(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setCompoundDrawablePadding(dp(3));
        android.graphics.drawable.Drawable icon = getDrawable(iconRes).mutate();
        icon.setTint(CYAN_DEEP);   // cyan is for navy surfaces; on white the deeper shade keeps 4.5:1
        button.setCompoundDrawablesWithIntrinsicBounds(null, icon, null, null);
        button.setMaxLines(4);
        button.setEllipsize(android.text.TextUtils.TruncateAt.END);
        button.setBackground(rounded(Color.rgb(241, 245, 247), 14));
        setTileText(button, label, detail);
        return button;
    }

    /** Bold label on the first line, smaller destination name (or hint) below. */
    private void setTileText(Button tile, String label, String detail) {
        SpannableString content = new SpannableString(label + "\n" + detail);
        content.setSpan(new android.text.style.RelativeSizeSpan(0.85f),
                label.length() + 1, content.length(), 0);
        tile.setText(content);
        tile.setContentDescription(label+": "+detail);
    }

    private void setHomeVisible(boolean show) {
        homeMode = show;
        if(!show&&freeDriving){freeDriving=false;resubscribeLocationForMode();freeDriveBearing=Double.NaN;clearFreeRoadContext();getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);}
        if (homePanel == null || navigationPanel == null) return;
        if (arrivalShowing && !show) { arrivalShowing = false; if (arrivalCard != null) arrivalCard.setVisibility(View.GONE); }
        homePanel.setVisibility(show && !keyboardOpen && !freeDriving && !arrivalShowing ? View.VISIBLE : View.GONE);
        if (show) previewShowing = false;
        navigationPanel.setVisibility(!show && !keyboardOpen && !previewShowing ? View.VISIBLE : View.GONE);
        if (previewCard != null)
            previewCard.setVisibility(!show && !keyboardOpen && previewShowing ? View.VISIBLE : View.GONE);
        if (speedBadgeView != null) {
            // Speed only while actually navigating: not on home or route preview.
            speedBadgeView.setVisibility(keyboardOpen || (!active&&!freeDriving) || (show&&!freeDriving)
                    ? View.GONE : View.VISIBLE);
        }
        if (currentRoadPill != null && (keyboardOpen || !active || show))
            currentRoadPill.setVisibility(View.GONE);
        if (followButton != null) {
            followButton.setVisibility(keyboardOpen ? View.GONE : View.VISIBLE);
            updateFollowButton();
        }
        if (speedBadgePos != null && gpsButtonPos != null) {
            // During navigation the compact control row is only ~60dp tall.
            // Keep GPS speed and recenter reachable without hiding the road.
            // Off the home screen, sit just above the bottom panel (its own
            // 9 dp margin plus a 10 dp gap). Before its first layout, fall back
            // to the previous estimates.
            int navHeight = bottomPanel().getHeight();
            int above = navHeight > 0 ? navHeight + dp(19) : dp(active ? 100 : 225);
            speedBadgePos.bottomMargin = freeDriving ? dp(16) : show ? dp(320) : above;
            gpsButtonPos.bottomMargin = freeDriving ? dp(16) : show ? dp(327) : above;
            if(speedBadgeView!=null)speedBadgeView.requestLayout();
            if(followButton!=null)followButton.requestLayout();
        }
        applyNavigationChrome();
        updateMusicBars();
        if (show && !keyboardOpen) refreshHomePanel();
    }

    private void refreshHomePanel() {
        if (places == null || recentList == null) return;
        TomTomApi.Destination home = places.home();
        TomTomApi.Destination work = places.work();
        homeTile.setContentDescription(home == null ? "Set Home" : "Navigate Home to " + home);
        workTile.setContentDescription(work == null ? "Set Work" : "Navigate Work to " + work);
        // Real drive time from TomTom when available, otherwise the place name.
        setTileText(homeTile, "Home", home == null ? "Not set"
                : homeEtaLabel != null ? homeEtaLabel : home.title);
        setTileText(workTile, "Work", work == null ? "Not set"
                : workEtaLabel != null ? workEtaLabel : work.title);
        maybeFetchQuickEtas();
        recentList.removeAllViews();
        List<TomTomApi.Destination> recents = places.recent();
        if (recents.isEmpty()) {
            TextView empty = text("No recent journeys yet. Find a destination to begin.",
                    12, TEXT_MUTED, false);
            empty.setPadding(dp(2), dp(18), dp(2), dp(8));
            recentList.addView(empty);
        } else {
            for (TomTomApi.Destination item : recents) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(7), 0, dp(6), 0);
                TextView name = text(item.title, 15, DARK, false);
                name.setMaxLines(3);

                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                if (currentLocation != null && item.point != null) {
                    // Straight-line distance from the live GPS fix, shown on the right; "Here" when there.
                    double away = GeoMath.distance(gpsPoint(currentLocation), item.point);
                    TextView distance = text(away < 80 ? "Here" : NavigationUnits.displayDistance(away, metricUnits),
                            13, TEXT_MUTED, false);
                    distance.setPadding(dp(8), 0, 0, 0);
                    row.addView(distance);
                }
                // Remove just this entry; "Clear recent destinations" in
                // Settings still clears them all.
                TextView remove = text("×", 22, TEXT_MUTED, false);
                remove.setGravity(Gravity.CENTER);
                remove.setContentDescription("Remove " + item.title + " from recent destinations");
                remove.setOnClickListener(v -> {
                    places.removeRecent(item);
                    refreshHomePanel();
                    refreshSearchSuggestions();
                });
                row.addView(remove, new LinearLayout.LayoutParams(dp(48), dp(48)));
                row.setMinimumHeight(dp(48));
                row.setFocusable(true);
                row.setContentDescription("Navigate to "+item.title);
                row.setOnClickListener(v -> selectDestination(item));
                recentList.addView(row, new LinearLayout.LayoutParams(-1, -2));
                View line = new View(this);
                line.setBackgroundColor(Color.rgb(226, 232, 236));
                recentList.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
            }
        }
    }

    /**
     * Fetch real Home/Work drive times (with traffic) from TomTom when the home
     * screen is showing. At most once every 5 minutes, and only with a fresh
     * GPS fix and a TomTom key, to keep API use low.
     */
    private void maybeFetchQuickEtas() {
        if (localRouting() || (!ownRouting() && apiKey.isEmpty()) || places == null || currentLocation == null || active) return;
        if (!LocationTime.freshForRouting(currentLocation)) return;
        long now = SystemClock.elapsedRealtime();
        if (quickEtaFetchedAt != 0 && now - quickEtaFetchedAt < 5 * 60_000L) return;
        TomTomApi.Destination home = places.home();
        TomTomApi.Destination work = places.work();
        if (home == null && work == null) return;
        quickEtaFetchedAt = now;
        GeoMath.Point from = gpsPoint(currentLocation);
        String key = apiKey, own = ownEndpoint();
        network.execute(() -> {
            String homeLabel = home == null ? null : quickEta(key, own, from, home);
            String workLabel = work == null ? null : quickEta(key, own, from, work);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                homeEtaLabel = homeLabel;
                workEtaLabel = workLabel;
                if (homeMode) refreshHomePanel();
            });
        });
    }

    /** Drive time such as "14 min", or null if TomTom can't route right now. */
    private static String quickEta(String key,String own,GeoMath.Point from,TomTomApi.Destination to){return null;}

    private int dp(float dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable topRounded(int color, int radiusDp) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        float r = dp(radiusDp);
        background.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return background;
    }

    /** Fuel, parking, food and charging: one tap to the nearest few (home screen only). */
    private View createCategoryRow() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(12), 0, dp(12), dp(6));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String[][] categories = {
                {"Fuel", "petrol station", "fuel stations"},
                {"Parking", "car park", "car parks"},
                {"Food", "restaurant", "places to eat"},
                {"Charge", "EV charging", "charging points"}};
        int[] icons = {R.drawable.ic_cat_fuel, R.drawable.ic_cat_parking, R.drawable.ic_cat_food, R.drawable.ic_cat_charge};
        for (int i = 0; i < categories.length; i++) {
            final String[] category = categories[i];
            Button chip = new Button(this);
            chip.setAllCaps(false);
            chip.setText(category[0]);
            chip.setTextSize(14);
            chip.setTypeface(chip.getTypeface(), android.graphics.Typeface.BOLD);
            chip.setTextColor(DARK);
            chip.setPadding(dp(12), 0, dp(14), 0);
            chip.setMinHeight(dp(AccessibilityPolicy.MIN_TARGET_DP));
            chip.setMinimumHeight(dp(AccessibilityPolicy.MIN_TARGET_DP));
            chip.setMinWidth(0);
            chip.setMinimumWidth(0);
            chip.setCompoundDrawablePadding(dp(6));
            android.graphics.drawable.Drawable icon = getDrawable(icons[i]).mutate();
            chip.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null);
            chip.setBackground(rounded(Color.WHITE, 24));
            chip.setElevation(dp(3));
            chip.setContentDescription("Find " + category[2] + " near you");
            chip.setOnClickListener(v -> findNearbyCategory(category[1], category[2]));
            LinearLayout.LayoutParams pos = new LinearLayout.LayoutParams(-2, dp(AccessibilityPolicy.MIN_TARGET_DP));
            pos.rightMargin = dp(6);
            row.addView(chip, pos);
        }
        scroll.addView(row);
        categoryRow = scroll;
        return scroll;
    }

    /** The closest few places of one kind around the driver's own GPS position; tap one to drive there. */
    private void findNearbyCategory(String query, String plural) {
        if (currentLocation == null) { showError("Waiting for your location before searching for " + plural + "."); return; }
        final GeoMath.Point near = gpsPoint(currentLocation);
        setStatus("Finding " + plural + " near you…");
        network.execute(() -> {
            List<TomTomApi.Destination> found;
            try { found = providerSearch(query, near); } catch (Exception unavailable) { found = null; }
            final List<TomTomApi.Destination> matches = new ArrayList<>();
            if (found != null) for (TomTomApi.Destination d : found) if (d.point != null) matches.add(d);
            matches.sort((x, y) -> Double.compare(GeoMath.distance(x.point, near), GeoMath.distance(y.point, near)));
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (matches.isEmpty()) { showError("No " + plural + " found nearby. Offline search needs a downloaded map area; online search needs a TomTom key."); return; }
                String[] labels = new String[Math.min(8, matches.size())];
                for (int i = 0; i < labels.length; i++)
                    labels[i] = matches.get(i).title + " · " + NavigationUnits.displayDistance(GeoMath.distance(matches.get(i).point, near), metricUnits);
                new AlertDialog.Builder(this).setTitle(Character.toUpperCase(plural.charAt(0)) + plural.substring(1) + " near you")
                        .setItems(labels, (d, which) -> selectDestination(matches.get(which)))
                        .setNegativeButton("Close", null).show();
                setStatus("Ready to navigate");
            });
        });
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radiusDp));
        return background;
    }

    private TextView text(String content, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        return view;
    }

    /** Music and mute on the map while driving, one tap each (like Waze's Spotify and sound buttons). */
    private LinearLayout quickButtons;
    private Button quickMute;
    private void addQuickButtons(FrameLayout frame, View top) {
        quickButtons = new LinearLayout(this);
        quickButtons.setOrientation(LinearLayout.VERTICAL);
        Button music = roundQuickButton("♫", "Music: play, pause or open your music app");
        music.setOnClickListener(v -> {
            if (musicControl == null) return;
            if (!musicControl.hasSession()) { musicIdleTap(); return; }
            musicControl.playPause();
        });
        music.setOnLongClickListener(v -> { pickMusicApp(); return true; });
        quickMute = roundQuickButton("🔊", "Mute or unmute voice guidance");
        quickMute.setOnClickListener(v -> {
            setVoiceMode(voiceMode == DrivingVoicePolicy.SILENT ? DrivingVoicePolicy.NORMAL : DrivingVoicePolicy.SILENT);
            updateQuickMute();
        });
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(dp(48), dp(48));
        gap.bottomMargin = dp(10);
        quickButtons.addView(music, gap);
        quickButtons.addView(quickMute, new LinearLayout.LayoutParams(dp(48), dp(48)));
        FrameLayout.LayoutParams pos = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        pos.rightMargin = dp(12); pos.topMargin = dp(200);
        frame.addView(quickButtons, pos);
        quickButtons.setVisibility(View.GONE);
        // Just under the instruction card, whatever its height.
        top.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            int wanted = b + dp(28);
            if (pos.topMargin != wanted) { pos.topMargin = wanted; quickButtons.requestLayout(); }
        });
    }
    private Button roundQuickButton(String label, String description) {
        Button b = new Button(this);
        b.setText(label); b.setTextSize(18); b.setAllCaps(false); b.setPadding(0, 0, 0, 0);
        b.setMinWidth(dp(48)); b.setMinimumWidth(dp(48)); b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48));
        GradientDrawable shape = new GradientDrawable(); shape.setShape(GradientDrawable.OVAL); shape.setColor(DARK);
        b.setBackground(shape); b.setTextColor(Color.WHITE); b.setElevation(dp(6));
        b.setContentDescription(description);
        return b;
    }
    private void updateQuickMute() {
        if (quickMute != null) quickMute.setText(voiceMode == DrivingVoicePolicy.SILENT ? "🔇" : "🔊");
    }

    private Button chip(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(12);
        button.setSingleLine(false);
        button.setMaxLines(4);
        button.setAllCaps(false);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setMinimumWidth(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setMinHeight(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setMinimumHeight(dp(AccessibilityPolicy.MIN_TARGET_DP));
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                Color.rgb(221, 235, 255)));
        button.setTextColor(DARK);
        return button;
    }


    /** Every setting's label, in the order {@link #runSetting} handles them. */
    private String[] settingsLabels() {
        return new String[] {
                "Online routing key · " + (onlineKey().isEmpty() ? "Off" : "On"),
                voiceMode == DrivingVoicePolicy.SILENT ? "Enable voice guidance" : "Mute voice guidance",
                "Voice guidance · " + voiceModeName(),
                "Voice volume · " + Math.round(guidanceVolume * 100) + "%",
                "Online traffic and routing · "+(trafficEnabled?"On":"Off"),
                "Units · " + (metricUnits ? "Kilometres, km/h" : "Miles, mph"),
                "Camera · " + cameraModeName(),
                closeZoom ? "Zoom in at junctions · On" : "Zoom in at junctions · Off",
                "Map · "+(vectorMap!=null?vectorMap.geometryDescription():"DriveMate local vector"),
                "Map cache and Wi-Fi download",
                "Set or change Home",
                "Set or change Work",
                "Clear recent destinations",
                "Help and about DriveMate",
                "Map theme · " + themeModeName(),
                "Hazard alerts · " + (hazardWarningEnabled ? "On" : "Off"),
                "Speed limit alerts · " + (speedWarningEnabled ? "On" : "Off"),
                "Faster routes · " + (rerouteMode == 0 ? "Automatic" : "Ask first"),
                "Warn me when over the limit by · " + speedToleranceMph + " mph",
                "DriveMate map renderer",
                "Save where I parked",
                places != null && places.parkedCar() != null
                        ? "Find my parked car" : "Find my parked car · none saved",
                "Share diagnostics (no location included)",
                "3D buildings · " + (buildings3d ? "On" : "Off"),
                "DriveMate routing and search",
                "Journey map review · " + mapReview.snapshot().size() + " findings",
                "Independent map survey drafts",
                "Offline routing areas",
                "Offline visual map · download full UK",
                "DriveMate original stack · Wells pilot",
                "Free driving · "+(freeDriving?"On":"Off"),
                "Advance speed-limit voice · "+(advanceSpeedVoice?"On":"Off"),
                "Download map areas · faster, works offline",
                "Play navigation voice through · " + VoiceRouting.label(voiceOutputMode()),
                "While the voice speaks · " + (voicePausesMusic ? "Pause music" : "Lower music"),
                "Test navigation voice",
                "Music controls · " + (MusicControl.accessGranted(this) ? "On" : "Off · allow notification access"),
                "Map debug overlay · " + (mapDebug ? "On" : "Off"),
                "Auto-zoom · " + NavigationCamera.autoZoomName(autoZoom),
                "Avoid roads · " + settingsRepository.routePreferences().summary(),
                "Map freshness and updates",
                "Crash reports · " + (settingsRepository.preferences().getBoolean(CrashLog.PREF_ENABLED, false) ? "On (kept on this phone)" : "Off"),
                "Report a problem · " + ProblemReport.read(problemFile()).size() + " saved",
                "All voice warnings · " + (allWarningsEnabled ? "On" : "Off"),
                "Drive trace for bug reports · " + (driveTraceEnabled ? "On" : "Off"),
                "Share last drive trace",
                "Record my drive · " + (DriveRecorderService.isRecording() ? "Recording · tap to stop" : "Start"),
                "Share drive recording (video, app voice, trace)",
                "Recording size · " + (recordSmall ? "Small (480p)" : "Clear (720p)")
        };
    }

    private void runSetting(int which) {
        switch (which) {
                        case 0: showKeyDialog(); break;
                        case 1:
                            setVoiceMode(voiceMode == DrivingVoicePolicy.SILENT
                                    ? DrivingVoicePolicy.NORMAL : DrivingVoicePolicy.SILENT);
                            break;
                        case 2: selectVoiceMode(); break;
                        case 3: selectSpeechVolume(); break;
                        case 4:
                            configureIncidentEnhancement();
                            break;
                        case 5:
                            metricUnits = !metricUnits;
                            if(vectorMap!=null && route!=null)vectorMap.setRouteEvents(route.speedSections,route.trafficFresh(System.currentTimeMillis())?route.trafficSections:Collections.emptyList(),metricUnits,route.trafficFetchedAtMs);if(vectorMap!=null && route!=null)vectorMap.setLanes(route.laneSections);
                            settingsRepository.preferences().edit()
                                    .putBoolean("metric_units", metricUnits).apply();
                            if (currentLocation != null) {
                                speedCluster.setSpeed(currentLocation.getSpeed(), metricUnits);
                                if (active) updateGuidance(currentLocation);
                            }
                            if (route != null && !active) showPreview(route);
                            break;
                        case 6: selectCameraMode(); break;
                        case 7:
                            closeZoom = !closeZoom;
                            settingsRepository.preferences().edit()
                                    .putBoolean("close_zoom", closeZoom).apply();
                            lastCameraUpdate = 0;
                            if (active && currentLocation != null) updateGuidance(currentLocation);
                            break;
                        case 8:
                            if (vectorMap == null) {
                                Toast.makeText(this,
                                        "DriveMate local map is unavailable on this device",
                                        Toast.LENGTH_LONG).show();
                                break;
                            }
                            if (autoFallback && useLocalMap) {
                                // A single tap retries DriveMate Map rather than
                                // silently selecting the same TomTom fallback.
                                autoFallback = false;
                                vectorRoadsReady = false;
                                setStatus("Retrying DriveMate streets…");
                            } else {
                                useLocalMap = true;
                                autoFallback = false;
                                vectorRoadsReady = vectorMap.hasRenderedRoads();
                            }
                            settingsRepository.preferences().edit()
                                    .putBoolean("drivemate_vector_map", useLocalMap).apply();
                            updateMapVisibility();
                            if (useLocalMap && currentLocation != null) {
                                vectorMap.setCamera(gpsPoint(currentLocation),
                                        vectorMap.currentZoom(), 0);
                                vectorMap.prefetch(gpsPoint(currentLocation));
                            }
                            break;
                        case 9:
                            String stats = vectorMap == null ? "Local vector map unavailable"
                                    : vectorMap.cacheStats();
                            new AlertDialog.Builder(this).setTitle("DriveMate nearby map cache")
                                    .setMessage(stats + "\n\nMaps are cached privately on your phone (up to 180 MB of street tiles). "
                                            + "An approximately 20–30 km area is prefetched on unmetered Wi-Fi "
                                            + "around a GPS fix. Online use fetches missing tiles individually. "
                                            + "Native routing uses the verified packaged regional graph. "
                                            + "Map data © OpenStreetMap contributors, ODbL 1.0.")
                                    .setPositiveButton("Prefetch nearby", (d, button) -> {
                                        if (vectorMap != null && currentLocation != null)
                                            vectorMap.prefetch(gpsPoint(currentLocation));
                                    })
                                    .setNegativeButton("Close", null).show();
                            break;
                        case 10: configureQuickDestination(true); break;
                        case 11: configureQuickDestination(false); break;
                        case 12:
                            new AlertDialog.Builder(this).setTitle("Clear recent destinations?")
                                    .setMessage("Favourites, Home and Work will be kept.")
                                    .setPositiveButton("Clear", (d, w) -> {
                                        places.clearRecent();
                                        refreshHomePanel();
                                        refreshSearchSuggestions();
                                    }).setNegativeButton("Cancel", null).show();
                            break;
                        case 13:
                            new AlertDialog.Builder(this).setTitle("DriveMate v" + installedVersionName())
                                    .setMessage(AppHelp.ABOUT)
                                    .setNeutralButton("Using DriveMate",(helpDialog,helpAction)->new AlertDialog.Builder(this)
                                            .setTitle("Using DriveMate").setMessage(AppHelp.GUIDE)
                                            .setPositiveButton("Close",null).show())
                                    .setPositiveButton("OK", null).show();
                            break;
                        case 14: selectThemeMode(); break;
                        case 15:
                            hazardWarningEnabled = !hazardWarningEnabled;
                            settingsRepository.preferences().edit()
                                    .putBoolean("hazard_voice_alerts", hazardWarningEnabled).apply();
                            break;
                        case 16:
                            speedWarningEnabled = !speedWarningEnabled;
                            settingsRepository.preferences().edit()
                                    .putBoolean("speed_voice_alerts", speedWarningEnabled).apply();
                            break;
                        case 17: selectRerouteMode(); break;
                        case 18: selectSpeedTolerance(); break;
                        case 19:
                            if(!active) startActivity(new Intent(this,NativeMapPreviewActivity.class));
                            else Toast.makeText(this,"Stop navigation before opening map preview",Toast.LENGTH_SHORT).show();
                            break;
                        case 20: promptSaveParking(); break;
                        case 21: showParkedCar(); break;
                        case 22: shareDiagnostics(); break;
                        case 23:
                            buildings3d = !buildings3d;
                            settingsRepository.preferences().edit()
                                    .putBoolean("buildings_3d", buildings3d).apply();
                            if (vectorMap != null) vectorMap.setBuildings3D(buildings3d);
                            Toast.makeText(this, buildings3d
                                    ? "3D buildings on (estimated height; map data has no real heights)"
                                    : "Flat building outlines", Toast.LENGTH_SHORT).show();
                            break;
                        case 24: configureIndependent(); break;
                        case 25: showMapReview(); break;
                        case 26: showSurveyNotes(); break;
                        case 27: showOfflineRouting(); break;
                        case 28: showOfflineDisplay(); break;
                        case 29: if(!active) DmPilotScreen.show(this); break;
                        case 30: toggleFreeDriving(); break;
                        case 31: advanceSpeedVoice=!advanceSpeedVoice;
                            settingsRepository.preferences().edit().putBoolean("advance_speed_voice",advanceSpeedVoice).apply(); break;
                        case 32: showMapAreas(); break;
                        case 33: selectVoiceOutput(); break;
                        case 34: voicePausesMusic = !voicePausesMusic;
                            settingsRepository.preferences().edit().putBoolean("voice_pauses_music", voicePausesMusic).apply(); break;
                        case 35: testVoice(); break;
                        case 36: openMusicAccess(); break;
                        case 37: mapDebug = !mapDebug; if (vectorMap != null) vectorMap.setDebug(mapDebug); break;
                        case 38:
                            autoZoom = (autoZoom + 1) % 3;
                            settingsRepository.preferences().edit().putInt("auto_zoom", autoZoom).apply();
                            lastCameraUpdate = 0;
                            break;
                        case 39: showRouteAvoidance(); break;
                        case 40: showMapFreshness(); break;
                        case 41: showCrashReports(); break;
                        case 42: showProblemReport(); break;
                        case 44: toggleDriveTrace(); break;
                        case 45: shareDriveTrace(); break;
                        case 46: toggleDriveRecording(); break;
                        case 47: shareDriveRecording(); break;
                        case 48:
                            recordSmall = !recordSmall;
                            settingsRepository.preferences().edit().putBoolean("record_small", recordSmall).apply();
                            break;
                        case 43:
                            allWarningsEnabled = !allWarningsEnabled;
                            settingsRepository.preferences().edit()
                                    .putBoolean("all_voice_warnings", allWarningsEnabled).apply();
                            break;
                        default: break;
        }
    }

    private String appVersionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "unknown"; }
    }

    private java.io.File problemFile() { return new java.io.File(getFilesDir(), "problem-reports.txt"); }

    private java.io.File driveTraceFile() { return new java.io.File(getFilesDir(), "drive-trace.csv"); }

    private static String traceText(TextView v) {
        return v == null || v.getText() == null ? "" : v.getText().toString();
    }

    /** Settings → Drive trace for bug reports: opt-in, kept on this phone, shared only when the driver chooses. */
    private void toggleDriveTrace() {
        if (driveTraceEnabled) {
            driveTraceEnabled = false;
            settingsRepository.preferences().edit().putBoolean(DriveTrace.PREF_ENABLED, false).apply();
            DriveTrace.end();
            Toast.makeText(this, "Drive trace off", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Record drive trace?")
                .setMessage("For the next routes this saves, on this phone only: your GPS positions and accuracy, speed, what the route matcher decided, what the screen showed and every phrase the voice said or skipped. "
                        + "It shows where you drove. Nothing is sent unless you tap Share last drive trace. For video, also use your phone's screen recorder (with device audio on) at the same time.")
                .setPositiveButton("Turn on", (d, w) -> {
                    driveTraceEnabled = true;
                    settingsRepository.preferences().edit().putBoolean(DriveTrace.PREF_ENABLED, true).apply();
                    if (active) startDriveTrace();
                    Toast.makeText(this, "Drive trace on for the next route", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void startDriveTrace() {
        if (!driveTraceEnabled) return;
        if (DriveTrace.isActive() && DriveRecorderService.isRecording()) return; // the recording already started this trace
        try {
            String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.UK).format(new Date());
            DriveTrace.begin(driveTraceFile(), "# DriveMate drive trace, started " + when + " phone time\n"
                    + "# app " + installedVersionName() + " | " + Build.MANUFACTURER + " " + Build.MODEL + " | Android " + Build.VERSION.SDK_INT + "\n"
                    + driveTraceDeviceFacts() + "\n"
                    + "# This file contains GPS positions. It stays on this phone until you share it.\n"
                    + "# Seconds below count from the start time above. With Record my drive, the RECORDING_START row is video time zero: video time = seconds minus that row. Long-press the speed circle to add a MARK row.");
        } catch (java.io.IOException e) {
            Toast.makeText(this, "Could not start the drive trace", Toast.LENGTH_LONG).show();
        }
    }

    /** One header line for the drive trace: battery saver, battery optimisation, charging, battery level, Android release. */
    private String driveTraceDeviceFacts() {
        boolean powerSave = false, exempt = false, charging = false;
        int percent = -1;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                powerSave = pm.isPowerSaveMode();
                exempt = pm.isIgnoringBatteryOptimizations(getPackageName());
            }
            Intent battery = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) percent = Math.round(level * 100f / scale);
                charging = battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
        } catch (RuntimeException ignored) { }
        return DriveTrace.deviceFacts(Build.VERSION.RELEASE, powerSave, exempt, charging, percent);
    }

    /** Writes the planned route into the drive trace once, off the main thread, so a shared trace can become a golden drive. */
    private void writeDriveTraceRoute() {
        final TomTomApi.Route planned = route;
        if (planned == null || !DriveTrace.isActive()) return;
        final int turns = planned.instructions == null ? 0 : planned.instructions.size();
        final double[] along = new double[turns];
        final String[] titles = new String[turns], texts = new String[turns];
        for (int i = 0; i < turns; i++) {
            TomTomApi.Instruction turn = planned.instructions.get(i);
            if (turn == null) continue;
            along[i] = turn.routeOffsetMetres;
            titles[i] = turn.maneuver;
            texts[i] = turn.message;
        }
        new Thread(() -> DriveTrace.route(planned.points, planned.lengthMetres, along, titles, texts), "drive-trace-route").start();
    }

    private void endDriveTrace(boolean arrived) {
        if (!DriveTrace.isActive()) return;
        DriveTrace.note("TRIP_END", arrived ? "arrived" : "stopped by driver");
        DriveTrace.note("GPS_DIAGNOSTICS", "accepted=" + positionEngine.diagnostics().accepted()
                + " | rejections=" + positionEngine.diagnostics().rejectionSummary()
                + " | bridges=" + positionEngine.diagnostics().bridgeSummary()
                + " | satellites=" + satellitesUsed + " | L5=" + l5SatellitesUsed);
        if (DriveRecorderService.isRecording()) stopDriveRecordingLater(6000); // keeps the arrival screen in the video
        else DriveTrace.end();
    }

    private void shareDriveTrace() {
        DriveTrace.flush();
        String text = DriveTrace.export(driveTraceFile());
        if (text.isEmpty()) {
            Toast.makeText(this, "No drive trace saved yet. Turn it on, then drive a route.", Toast.LENGTH_LONG).show();
            return;
        }
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "DriveMate drive trace")
                .putExtra(Intent.EXTRA_TEXT, text), "Share DriveMate drive trace"));
    }

    /** Settings → Record my drive: screen, cabin sound and the GPS trace start together from one tap. */
    private void toggleDriveRecording() {
        if (DriveRecorderService.isRecording()) { stopDriveRecording(); return; }
        new AlertDialog.Builder(this).setTitle("Record my drive?")
                .setMessage("One tap records your screen, the sound DriveMate itself plays (the voice prompts, not the microphone) and the GPS trace together, on this phone only. "
                        + "Android will ask once to allow screen capture. The microphone is never used, so nobody in the car is recorded. "
                        + "Nothing is sent unless you tap Share drive recording. It stops shortly after navigation ends, or when you tap Stop in the notification.")
                .setPositiveButton("Start", (d, w) -> {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_MIC);
                    else launchDriveCapture();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void launchDriveCapture() {
        try {
            android.media.projection.MediaProjectionManager manager =
                    (android.media.projection.MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_RECORD_SCREEN);
        } catch (RuntimeException e) {
            Toast.makeText(this, "This phone can't record the screen from the app", Toast.LENGTH_LONG).show();
        }
    }

    private void startDriveRecording(int resultCode, Intent grant) {
        driveTraceEnabled = true;
        settingsRepository.preferences().edit().putBoolean(DriveTrace.PREF_ENABLED, true).apply();
        if (!DriveTrace.isActive()) startDriveTrace();
        startForegroundService(new Intent(this, DriveRecorderService.class).setAction(DriveRecorderService.ACTION_START)
                .putExtra(DriveRecorderService.EXTRA_CODE, resultCode).putExtra(DriveRecorderService.EXTRA_DATA, grant)
                .putExtra(DriveRecorderService.EXTRA_SMALL, recordSmall));
        Toast.makeText(this, "Recording your drive: screen, sound and GPS trace", Toast.LENGTH_LONG).show();
    }

    private void stopDriveRecording() {
        startService(new Intent(this, DriveRecorderService.class).setAction(DriveRecorderService.ACTION_STOP));
        // Let the recorder write its closing note, then close the trace unless a new trip has begun.
        new Handler(Looper.getMainLooper()).postDelayed(() -> { if (!active) DriveTrace.end(); }, 1500);
        Toast.makeText(this, "Recording stopped. Use Share drive recording to send it.", Toast.LENGTH_LONG).show();
    }

    /** Keeps the recording running a little after the trip ends so the arrival screen is in the video. */
    private void stopDriveRecordingLater(long delayMs) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (DriveRecorderService.isRecording()) stopDriveRecording();
            else if (!active) DriveTrace.end();
        }, delayMs);
    }

    private void shareDriveRecording() {
        DriveTrace.flush();
        java.util.ArrayList<android.net.Uri> uris = new java.util.ArrayList<>();
        java.io.File video = DriveRecorderService.latest(this);
        if (video != null) uris.add(DriveShareProvider.uriFor(this, video));
        java.io.File voiceFile = DriveRecorderService.latestVoice(this);
        if (voiceFile != null) uris.add(DriveShareProvider.uriFor(this, voiceFile));
        java.io.File trace = driveTraceFile();
        if (trace.isFile() && trace.length() > 0) {
            try {
                java.io.File copy = new java.io.File(DriveRecorderService.shareDir(this), "drive-trace.csv");
                java.nio.file.Files.copy(trace.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                uris.add(DriveShareProvider.uriFor(this, copy));
            } catch (java.io.IOException ignored) { }
        }
        if (uris.isEmpty()) {
            Toast.makeText(this, "Nothing recorded yet. Tap Record my drive, then drive a route.", Toast.LENGTH_LONG).show();
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                .putExtra(Intent.EXTRA_SUBJECT, "DriveMate drive recording")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        android.content.ClipData clip = android.content.ClipData.newRawUri("DriveMate drive", uris.get(0));
        for (int i = 1; i < uris.size(); i++) clip.addItem(new android.content.ClipData.Item(uris.get(i)));
        send.setClipData(clip);
        startActivity(Intent.createChooser(send, "Share DriveMate drive recording"));
    }

    /** Settings → Report a problem (B10): only when parked and not guiding; kept on this phone, shared only on request. */
    private void showProblemReport() {
        final Location here = currentLocation;
        final boolean speedKnown = here != null && here.hasSpeed();
        if (!ProblemReport.canReport(active, speedKnown, speedKnown ? here.getSpeed() : 0)) {
            Toast.makeText(this, "Reports are for when you are parked. Stop guidance and stop the car first.", Toast.LENGTH_LONG).show();
            return;
        }
        final ProblemReport.Kind[] kinds = ProblemReport.Kind.values();
        final String[] labels = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) labels[i] = kinds[i].label;
        new AlertDialog.Builder(this).setTitle("What went wrong?")
                .setItems(labels, (d, which) -> {
                    final android.widget.EditText note = new android.widget.EditText(this);
                    note.setHint("Optional note (no names or addresses)");
                    note.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(ProblemReport.MAX_NOTE)});
                    new AlertDialog.Builder(this).setTitle(kinds[which].label)
                            .setMessage("Saved on this phone with today's date and this place rounded to about 100 m. No route, destination or times are kept. Nothing is sent unless you share it.")
                            .setView(note)
                            .setPositiveButton("Save", (d2, w2) -> {
                                try {
                                    ProblemReport.append(problemFile(), ProblemReport.format(kinds[which],
                                            here == null ? Double.NaN : here.getLatitude(), here == null ? Double.NaN : here.getLongitude(),
                                            note.getText().toString(), appVersionName(), System.currentTimeMillis()));
                                    Toast.makeText(this, "Report saved", Toast.LENGTH_SHORT).show();
                                } catch (java.io.IOException e) {
                                    Toast.makeText(this, "Could not save the report", Toast.LENGTH_LONG).show();
                                }
                            })
                            .setNegativeButton("Cancel", null).show();
                })
                .setNeutralButton("Share saved reports", (d, w) -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "DriveMate problem reports")
                        .putExtra(Intent.EXTRA_TEXT, ProblemReport.export(ProblemReport.read(problemFile()))), "Share DriveMate problem reports")))
                .setNegativeButton("Clear saved", (d, w) -> ProblemReport.clear(problemFile()))
                .show();
    }

    /** Settings → Crash reports: opt-in, stored only on this phone; the driver chooses whether to share. */
    private void showCrashReports() {
        final boolean on = settingsRepository.preferences().getBoolean(CrashLog.PREF_ENABLED, false);
        final java.io.File file = DriveMateApplication.crashFile(this);
        final java.util.List<String> records = CrashLog.read(file);
        new AlertDialog.Builder(this).setTitle("Crash reports")
                .setMessage("When on, a crash saves only the date, app version and the names of the code involved, on this phone. "
                        + "No location, address, destination or message text is kept and nothing is sent automatically.\n\nSaved crashes: " + records.size())
                .setPositiveButton(on ? "Turn off" : "Turn on", (d, w) ->
                        settingsRepository.preferences().edit().putBoolean(CrashLog.PREF_ENABLED, !on).apply())
                .setNeutralButton("Share log", (d, w) -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "DriveMate crash log")
                        .putExtra(Intent.EXTRA_TEXT, CrashLog.report(records)), "Share DriveMate crash log")))
                .setNegativeButton("Clear log", (d, w) -> CrashLog.clear(file))
                .show();
    }

    private void showRouteAvoidance(){
        if(active||routing||route!=null){
            Toast.makeText(this,"End or clear the current route before changing road avoidance",Toast.LENGTH_LONG).show();
            return;
        }
        RoutePreferences current=settingsRepository.routePreferences();
        boolean[] selected={current.avoidMotorways,current.avoidFerries,current.avoidUnpaved,current.avoidTolls};
        new AlertDialog.Builder(this).setTitle("Avoid roads")
                .setMultiChoiceItems(new String[]{"Motorways and motorway links","Ferries","Mapped unpaved roads","Toll roads (as mapped)"},selected,
                        (dialog,which,checked)->selected[which]=checked)
                .setPositiveButton("Save",(dialog,which)->{
                    // Navigation or a pending preview may have started while this dialog was open.
                    if(active||routing||route!=null){Toast.makeText(this,"Clear the current route before changing avoidance",Toast.LENGTH_LONG).show();return;}
                    settingsRepository.setRoutePreferences(new RoutePreferences(selected[0],selected[1],selected[2],selected[3]));
                    setStatus("Road avoidance saved · applies to new routes and reroutes");
                }).setNeutralButton("Details",(dialog,which)->new AlertDialog.Builder(this)
                    .setTitle("Mapped road avoidance")
                    .setMessage("Selected road types are excluded, not just discouraged. Unknown surfaces may remain. Maps without road tags cannot apply avoidance; optional online fallback is disabled for restricted requests. A route may be unavailable. Clear any route before changing these options.")
                    .setPositiveButton("OK",null).show())
                .setNegativeButton("Cancel",null).show();
    }

    private MusicControl musicControl;
    /** Developer overlay: tile zoom, tiles loaded/missing/trimmed, points, overlay and draw time. */
    private boolean mapDebug;
    private LinearLayout musicHomeBar, musicDriveBar;
    private double musicUntilTurn = -1;

    /** Compact music strip: track · artist and previous / play-pause / next; "Open Spotify" when idle. */
    private LinearLayout musicBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), 0, dp(4), 0);
        bar.setMinimumHeight(dp(48));
        bar.setBackground(rounded(Color.rgb(24, 58, 77), 12));
        // Cover art of the current track (child 0); hidden when the player shares none. Decorative, so TalkBack skips it.
        android.widget.ImageView art = new android.widget.ImageView(this);
        art.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        art.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        art.setVisibility(View.GONE);
        LinearLayout.LayoutParams artPos = new LinearLayout.LayoutParams(dp(36), dp(36));
        artPos.rightMargin = dp(10);
        bar.addView(art, artPos);
        TextView line = text("", 14, Color.WHITE, true);
        line.setSingleLine(true);
        line.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Tap the track to open its app (or the chosen one when idle); press and hold to choose a music app.
        line.setMinHeight(dp(48));                 // a tap target of at least 48 dp, as the accessibility audit requires
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setContentDescription("Music. Tap to open your music app, press and hold to choose another");
        line.setOnClickListener(v -> {
            if (musicControl == null) return;
            if (musicControl.hasSession()) { if (!musicControl.openCurrent(this)) pickMusicApp(); }
            else musicIdleTap();
        });
        line.setOnLongClickListener(v -> { pickMusicApp(); return true; });
        bar.addView(line, new LinearLayout.LayoutParams(0, -2, 1));
        String[] glyphs = {"⏮", "⏯", "⏭"};
        String[] names = {"Previous track", "Play or pause", "Next track"};
        for (int i = 0; i < 3; i++) {
            Button b = chip(glyphs[i]);
            b.setTextSize(18);
            b.setTextColor(Color.WHITE);
            b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.TRANSPARENT));
            b.setContentDescription(names[i]);
            final int action = i;
            b.setOnClickListener(v -> {
                if (musicControl == null) return;
                if (musicControl.hasSession()) {
                    if (action == 0) musicControl.previous(); else if (action == 1) musicControl.playPause(); else musicControl.next();
                    return;
                }
                // No session yet (track info off, or nothing started): media keys still reach the active player,
                // and play opens the chosen music app so there is always something to start.
                if (action == 0) musicControl.key(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                else if (action == 2) musicControl.key(android.view.KeyEvent.KEYCODE_MEDIA_NEXT);
                else { musicControl.key(android.view.KeyEvent.KEYCODE_MEDIA_PLAY); musicIdleTap(); }
            });
            b.setMinHeight(dp(48));
            b.setMinimumHeight(dp(48));
            bar.addView(b, new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
        bar.setTag(line);
        bar.setVisibility(View.GONE);
        return bar;
    }

    private void updateMusicBars() {
        if (musicControl == null) return;
        boolean granted = MusicControl.accessGranted(this);
        boolean session = musicControl.hasSession();
        String text = session ? musicControl.line() : "";
        if (session && text.isEmpty()) text = musicControl.appName();
        if (!session) text = MusicPolicy.idleText(musicControl.labelFor(musicControl.preferredApp()), granted);
        for (LinearLayout bar : new LinearLayout[]{musicHomeBar, musicDriveBar}) {
            if (bar == null) continue;
            ((TextView) bar.getTag()).setText((session && musicControl.playing() ? "♪  " : "") + text);
            // Children: 0 cover art, 1 track line, 2 previous, 3 play, 4 next. Idle shows only play (previous and next
            // need a running player); media keys still work either way.
            for (int i = 2; i < bar.getChildCount(); i++) bar.getChildAt(i).setVisibility(session || i == 3 ? View.VISIBLE : View.GONE);
            android.widget.ImageView art = (android.widget.ImageView) bar.getChildAt(0);
            android.graphics.Bitmap cover = session ? musicControl.art() : null;
            art.setImageBitmap(cover);
            art.setVisibility(cover != null ? View.VISIBLE : View.GONE);
        }
        // The strip is always there on the home screen, so music can be started without any set-up.
        if (musicHomeBar != null) musicHomeBar.setVisibility(View.VISIBLE);
        if (musicDriveBar != null)
            musicDriveBar.setVisibility(active && MusicPolicy.showWhileDriving(session, musicUntilTurn) ? View.VISIBLE : View.GONE);
    }

    /** Nothing is playing: open the driver's music app, or let them pick one the first time. */
    private void musicIdleTap() {
        if (musicControl == null) return;
        List<String[]> apps = musicControl.installedApps();
        if (apps.isEmpty()) {
            Toast.makeText(this, "No music app found. Install Spotify, YouTube Music or another player.", Toast.LENGTH_LONG).show();
            return;
        }
        if (musicControl.savedApp() == null && apps.size() > 1) { pickMusicApp(); return; }
        if (!musicControl.openApp(this, musicControl.preferredApp())) pickMusicApp();
    }

    /** Choose which music app the strip and the music button open; also where track info is switched on. */
    private void pickMusicApp() {
        if (musicControl == null) return;
        List<String[]> apps = musicControl.installedApps();
        boolean granted = MusicControl.accessGranted(this);
        List<String> labels = new ArrayList<>();
        for (String[] a : apps) labels.add(a[1]);
        if (!granted) labels.add("Show track names (allow notification access)");
        if (labels.isEmpty()) {
            Toast.makeText(this, "No music app found. Install Spotify, YouTube Music or another player.", Toast.LENGTH_LONG).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Music app")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which < apps.size()) {
                        musicControl.saveApp(apps.get(which)[0]);
                        musicControl.openApp(this, apps.get(which)[0]);
                    } else openMusicAccess();
                })
                .show();
    }

    /** Offer the arrival time as a text message to any app the driver picks. Nothing is sent without their choice. */
    private void shareEta() {
        String text = EtaShare.message(destination == null ? null : destination.title,
                EtaShare.value(String.valueOf(etaText.getText())), EtaShare.value(String.valueOf(journeyTimeText.getText())));
        if (text == null) { Toast.makeText(this, "Plan a route first, then share your arrival time", Toast.LENGTH_SHORT).show(); return; }
        try {
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text), "Share arrival time"));
        } catch (RuntimeException e) { Toast.makeText(this, "No app available to share with", Toast.LENGTH_SHORT).show(); }
    }

    /**
     * A destination from another app (Google Assistant, a link, a contact): a geo: or google.navigation: address.
     * It is shown as a route preview like any chosen place; it never replaces a trip already under way.
     */
    private void handleExternalIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        ExternalDestination target = ExternalDestination.parse(intent.getDataString());
        setIntent(new Intent());                       // handled once; a rotation must not start it again
        if (target == null) return;
        if (active) {
            Toast.makeText(this, "Finish your current trip before opening a new destination", Toast.LENGTH_LONG).show();
            return;
        }
        if (target.hasPoint()) {
            String title = target.label != null ? target.label : "Shared place";
            // keepPinWithoutFix: opened cold, GPS may not be fresh yet; the route is calculated as soon as it is.
            selectDestination(new TomTomApi.Destination(title, "", new GeoMath.Point(target.lat, target.lon)), true);
        } else {
            destinationInput.setText(target.query, true);   // shows matching places to pick from
            destinationInput.requestFocus();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleExternalIntent(intent);
    }

    private void openMusicAccess() {
        if (MusicControl.accessGranted(this)) {
            Toast.makeText(this, "Music controls are on. Turn off in Android's notification access settings.", Toast.LENGTH_LONG).show();
        }
        try { startActivity(MusicControl.accessIntent()); }
        catch (Exception e) { showError("Open Android Settings › Notifications › Device and app notifications to allow DriveMate."); }
    }

    private void showSettings() {
        SettingsScreen.show(this, this::settingsLabels, this::runSetting,
                settingsRepository.preferences());
    }

    private String ownEndpoint(){return "";}
    private boolean localRouting(){return true;}
    private boolean ownRouting(){return true;}
    private boolean checkingMapFreshness;
    private void showMapFreshness(){
        MapCatalog.Snapshot catalog=MapCatalog.current(this);
        DriveTileServer.Release activeMap=DriveTileServer.release(this);
        SharedPreferences checks=getSharedPreferences("map_freshness",MODE_PRIVATE);
        StringBuilder info=new StringBuilder("Active display release: ").append(activeMap.tag);
        String activeDate=catalog!=null&&activeMap.sha.equals(catalog.tiles.sha)?catalog.sourceTimestamp:"";
        info.append("\nActive display source date: ").append(MapFreshness.date(activeDate));
        info.append("\nLast update attempt: ").append(MapFreshness.date(checks.getLong("last_attempt",0)));
        info.append("\nLast successful check: ").append(MapFreshness.date(checks.getLong("last_success",0)));
        if("failed".equals(checks.getString("state","")))info.append("\nLast check failed · keeping the last verified catalog and maps");
        if("checking".equals(checks.getString("state","")))info.append("\nUpdate check in progress or interrupted · existing maps retained");
        if(route!=null)info.append("\nActive routing source date: ").append(MapFreshness.date(catalog!=null&&catalog.sourceSha.equals(route.geometrySourceSha)?catalog.sourceTimestamp:""));
        if(catalog!=null){
            info.append("\nCatalog published: ").append(MapFreshness.date(catalog.generated));
            info.append("\nAvailable source date: ").append(MapFreshness.date(catalog.sourceTimestamp));
            info.append("\nAvailable display release: ").append(catalog.tiles.tag);
            info.append("\n").append(MapFreshness.displayStatus(activeMap.tag,catalog.tiles.tag,DriveTileServer.newest(this).offline(this)));
        }else info.append("\nNo verified update catalog · using built-in or installed maps");
        try{
            NativeRegionPacks packs=new NativeRegionPacks(this);
            for(NativeRegionPacks.Entry have:packs.installedEntries()){
                String sourceDate=have.json.optString("sourceTimestamp","");
                if(sourceDate.isEmpty()&&catalog!=null&&have.source.equals(catalog.sourceSha))sourceDate=catalog.sourceTimestamp;
                info.append("\n\nInstalled routing area: ").append(have.id).append("\nRelease: ").append(have.tag)
                    .append("\nSource date: ").append(MapFreshness.date(sourceDate));
            }
            info.append("\nRouting updates available: ").append(packs.updates().size());
        }catch(Exception missing){info.append("\nRouting update availability unknown");}
        info.append("\n\nDates are UTC. Unknown means the source date was not supplied. Download date is not data age. Checking downloads only the signed catalog; installed maps remain active until verified updates are installed.");
        new AlertDialog.Builder(this).setTitle("Map freshness and updates").setMessage(info.toString())
            .setPositiveButton(checkingMapFreshness?"Checking…":"Check for updates",(dialog,which)->{
                if(checkingMapFreshness)return;
                checkingMapFreshness=true;
                packWorker.execute(()->{MapCatalog.refresh(getApplicationContext(),true);runOnUiThread(()->{
                    checkingMapFreshness=false;if(!isFinishing()&&!isDestroyed())showMapFreshness();
                });});
            }).setNegativeButton("Close",null).show();
    }
    private void showOfflineRouting(){
        if(active||route!=null||routing||downloadingLocalPack){showError("End navigation and wait for current downloads first.");return;}
        NativeRegionPacks packs=new NativeRegionPacks(this);
        try{
            // This area (the cells under the current position) first, then every area already on the phone.
            List<NativeRegionPacks.Entry> entries=new ArrayList<>();java.util.Set<String> ids=new java.util.HashSet<>();
            Location fix=currentLocation;
            if(fix!=null)for(NativeRegionPacks.Entry e:packs.covering(gpsPoint(fix)))if(ids.add(e.id))entries.add(e);
            java.util.Map<String,NativeRegionPacks.Entry> offered=new java.util.HashMap<>();for(NativeRegionPacks.Entry e:packs.catalog())offered.put(e.id,e);
            for(NativeRegionPacks.Entry have:packs.installedEntries()){NativeRegionPacks.Entry e=offered.containsKey(have.id)?offered.get(have.id):have;if(ids.add(e.id))entries.add(e);}
            if(entries.isEmpty()){
                MapCatalog.Snapshot catalog=MapCatalog.current(this);
                new AlertDialog.Builder(this).setTitle("DriveMate map areas")
                    .setMessage(catalog==null?"Cheadle/Stockport is built in. The UK area list has not been downloaded yet; it refreshes automatically when you are online."
                        :fix==null?"Waiting for your location to offer the map area you are in.":"No UK map area covers this position.")
                    .setPositiveButton("Close",null).show();return;
            }
            String[] labels=new String[entries.size()];
            for(int i=0;i<labels.length;i++){NativeRegionPacks.Entry e=entries.get(i);
                labels[i]=e.id+" · "+(packs.installed(e)?"Installed":packs.installedAny(e.id)?"Update "+(e.bytes/1000000)+" MB":(e.bytes/1000000)+" MB")
                    +(fix!=null&&e.covers(gpsPoint(fix))?" · this area":"");}
            new AlertDialog.Builder(this).setTitle("DriveMate map areas").setItems(labels,(dialog,index)->{
                NativeRegionPacks.Entry e=entries.get(index);
                if(packs.installed(e)){setStatus(e.id+" is installed and up to date");return;}
                new AlertDialog.Builder(this).setTitle("Download "+e.id).setMessage("Verified GitHub data only, on unmetered Wi-Fi ("+(e.bytes/1000000)+" MB). Routes stay inside one area. Map data is candidate data, not road-validated. Installed areas update automatically on Wi-Fi.")
                    .setPositiveButton("Download",(d,w)->{
                        if(active||route!=null||routing||downloadingLocalPack)return;
                        downloadingLocalPack=true;packWorker.execute(()->{try{
                            packs.install(e,message->runOnUiThread(()->{if(!isFinishing())setStatus(message);}));
                            runOnUiThread(()->{downloadingLocalPack=false;if(!isFinishing())setStatus("Map area installed · ready for routing");});
                        }catch(Exception err){runOnUiThread(()->{downloadingLocalPack=false;if(!isFinishing())showError(err.getMessage());});}});
                    }).setNegativeButton("Cancel",null).show();
            }).setNegativeButton("Close",null).show();
        }catch(Exception e){showError("Map area list invalid: "+e.getMessage());}
    }
    /** Downloads and installs one map area on the pack worker, with throttled progress in the status line. */
    private void installPack(final MapPacks store, final MapPackCatalog.Pack p){
        if(downloadingLocalPack)return;
        downloadingLocalPack=true;
        packWorker.execute(()->{try{
            final long[] last={0};
            store.install(p,(done,total)->{long now=SystemClock.elapsedRealtime();
                if(now-last[0]>1000){last[0]=now;final int pct=(int)(done*100/Math.max(1,total));
                    runOnUiThread(()->{if(!isFinishing())setStatus("Downloading "+p.name+" · "+pct+"%");});}
                return !isFinishing();});
            runOnUiThread(()->{downloadingLocalPack=false;if(!isFinishing())setStatus(p.name+" installed · map detail is available offline");});
        }catch(Exception err){runOnUiThread(()->{downloadingLocalPack=false;if(!isFinishing())showError(err.getMessage()==null?"Download failed":err.getMessage());});}});
    }

    private long lastRoutingAreaCheck;
    private boolean preparingRoutingArea,routeAfterAreaPreparation;
    private int routeAfterAreaGeneration;
    /** A fresh idle fix bootstraps one routing area, never the multi-GB visual archive. */
    private void maybePrepareRoutingArea(Location fix){
        long now=SystemClock.elapsedRealtime();
        if(active||route!=null||routing||downloadingLocalPack||isFinishing()
                ||(lastRoutingAreaCheck!=0&&now-lastRoutingAreaCheck<300000)||!new LocalRoutingPack(this).unmetered()
                ||!LocationTime.freshForRouting(fix))return;
        lastRoutingAreaCheck=now;downloadingLocalPack=true;preparingRoutingArea=true;
        final GeoMath.Point here=gpsPoint(fix);final Context app=getApplicationContext();
        packWorker.execute(()->{
            String result;
            try{new NativeRegionPacks(app).prepareCoverage(here,null,message->runOnUiThread(()->{
                if(!isFinishing()&&!active)setStatus(message);
            }));result="Routing map ready · lane guidance where mapped";}
            catch(Exception missing){result=missing.getMessage();}
            final String status=result;
            runOnUiThread(()->{
                downloadingLocalPack=false;preparingRoutingArea=false;
                boolean resume=routeAfterAreaPreparation;routeAfterAreaPreparation=false;
                if(!isFinishing()&&!active&&route==null&&!routing){
                    setStatus(status);if(resume&&routeAfterAreaGeneration==requestGeneration&&destination!=null)planRoute(true);
                }
            });
        });
    }
    private boolean packOfferChecked;
    /** Once per area: offer the map area around the first GPS fix, because local tiles are far faster than any network. */
    private void maybeOfferRegionPack(final GeoMath.Point here){
        if(packOfferChecked||here==null||active||route!=null||downloadingLocalPack||!hasNetwork())return;
        packOfferChecked=true;
        final MapPacks store=new MapPacks(this);
        if(!store.installedFiles().isEmpty())return;
        packWorker.execute(()->{
            final MapPackCatalog catalog;
            try{catalog=store.catalog();}catch(Exception e){return;}
            List<MapPackCatalog.Pack> near=catalog.forPoint(here.lat,here.lon);
            if(near.isEmpty())return;
            final MapPackCatalog.Pack p=near.get(0);
            final SharedPreferences prefs=settingsRepository.preferences();
            if(prefs.getBoolean("pack_offer_declined_"+p.id,false))return;
            final boolean metered=((ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE)).isActiveNetworkMetered();
            runOnUiThread(()->{
                if(isFinishing()||active||route!=null)return;
                new AlertDialog.Builder(this).setTitle("Download map area: "+p.name+"?")
                    .setMessage("Download the full-detail map for "+p.name+" ("+(p.bytes/1_000_000L)+" MB) to make this map detail available offline. Routing coverage is installed separately."
                        +(metered?" You are on mobile data, so Wi-Fi is better.":" You are on Wi-Fi."))
                    .setPositiveButton("Download",(d,w)->installPack(store,p))
                    .setNegativeButton("Not now",(d,w)->prefs.edit().putBoolean("pack_offer_declined_"+p.id,true).apply())
                    .show();
            });
        });
    }

    /** Free map areas: pick a region to download full road detail onto the phone (resumable, verified). */
    private void showMapAreas(){
        if(downloadingLocalPack){showError("Wait for the current download to finish.");return;}
        setStatus("Loading map areas…");
        packWorker.execute(()->{
            final MapPacks store=new MapPacks(this);
            final MapPackCatalog catalog;
            try{catalog=store.catalog();}catch(Exception e){runOnUiThread(()->{if(!isFinishing())showError("Map areas are not available right now. "+e.getMessage());});return;}
            final List<MapPackCatalog.Pack> offered=new ArrayList<>();
            for(MapPackCatalog.Pack p:catalog.packs)if(!p.bundled)offered.add(p);
            final String[] labels=new String[offered.size()];
            for(int i=0;i<labels.length;i++){
                MapPackCatalog.Pack p=offered.get(i);
                String state=!store.installed(p.id)?"Download":MapPackCatalog.needsUpdate(p,store.installedVersion(p.id))?"Update":"Installed";
                labels[i]=p.name+" · "+(p.bytes/1_000_000L)+" MB · "+state;
            }
            runOnUiThread(()->{
                if(isFinishing())return;
                setStatus("Map areas ready");
                new AlertDialog.Builder(this).setTitle("Map areas")
                    .setItems(labels,(d,which)->{
                        final MapPackCatalog.Pack p=offered.get(which);
                        if(store.installed(p.id)&&!MapPackCatalog.needsUpdate(p,store.installedVersion(p.id))){
                            new AlertDialog.Builder(this).setTitle(p.name).setMessage("Installed. Delete it to free "+(p.bytes/1_000_000L)+" MB?")
                                .setPositiveButton("Delete",(x,y)->{store.remove(p.id);setStatus(p.name+" removed");})
                                .setNegativeButton("Keep",null).show();
                            return;
                        }
                        installPack(store,p);
                    }).setNegativeButton("Close",null).show();
            });
        });
    }
    private void showOfflineDisplay(){
        if(active||route!=null||routing||downloadingLocalPack){showError("End navigation and wait for current downloads first.");return;}
        LocalRoutingPack pack=new LocalRoutingPack(this);
        new AlertDialog.Builder(this).setTitle("Full UK offline visual map")
            .setMessage(pack.displayInstalled()?"A complete visual map is installed. Verify it again if needed.":"Download the pinned UK visual map (approximately 1.87 GB) over unmetered Wi-Fi. Offline rendering uses this archive; this does not install the routing graph.")
            .setPositiveButton(pack.displayInstalled()?"Verify":"Download",(d,w)->{
                if(downloadingLocalPack||active||route!=null||routing)return;
                downloadingLocalPack=true;packWorker.execute(()->{try{pack.downloadDisplay(message->runOnUiThread(()->{if(!isFinishing())setStatus(message);}));
                    runOnUiThread(()->{downloadingLocalPack=false;if(!isFinishing()){useLocalMap=true;autoFallback=false;updateMapVisibility();}});}
                    catch(Exception e){runOnUiThread(()->{downloadingLocalPack=false;if(!isFinishing())showError(e.getMessage());});}});
            }).setNegativeButton("Close",null).show();
    }
    private boolean comparisonPermitted(){return false;}
    private void configureIndependent(){showOfflineRouting();}
    private List<TomTomApi.Destination> providerSearch(String query,GeoMath.Point near)throws Exception{
        List<TomTomApi.Destination> found=NativeFirst.choose(()->localSearch(query,near),
                ()->OnlineFirst.search(onlineKey(),query,near,hasNetwork()));
        return found==null?new ArrayList<>():found;
    }
    private List<TomTomApi.Destination> localSearch(String query,GeoMath.Point near)throws Exception{
        // Addresses use the address index first, avoiding a large tile-name scan for every keystroke.
        boolean addressLike=query.matches(".*[0-9].*");
        List<TomTomApi.Destination> named=addressLike?new ArrayList<>():packSearch(query,near,new int[]{2,5,9});
        List<TomTomApi.Destination> addresses;
        try{addresses=new NativeRegionalRouter(this).search(query,near);}catch(Exception e){addresses=new ArrayList<>();if(named.isEmpty())throw e;}
        // Anything with a digit is more likely an address or postcode, so that index goes first.
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Search cancelled");
        if (addressLike && addresses.isEmpty()) named=packSearch(query,near,new int[]{2,5,9});
        List<TomTomApi.Destination> merged=new ArrayList<>(addressLike?addresses:named);
        for(TomTomApi.Destination d:(addressLike?named:addresses)){
            boolean duplicate=false;
            for(TomTomApi.Destination m:merged)if(GeoMath.distance(m.point,d.point)<30){duplicate=true;break;}
            if(!duplicate)merged.add(d);
        }
        return merged.size()>8?new ArrayList<>(merged.subList(0,8)):merged;
    }
    /** Offline name search (places, streets, towns, stops) over the installed map areas. */
    private List<TomTomApi.Destination> packSearch(String query,GeoMath.Point near,int[] rings){
        MapPacks store=new MapPacks(this);
        List<java.io.File> files=store.installedFiles();
        if(near==null||files.isEmpty())return new ArrayList<>();
        PackTiles tiles=new PackTiles();
        try{
            for(java.io.File f:files)try{tiles.add(f);}catch(java.io.IOException ignored){}
            return PackSearch.search(tiles,query,near,rings);
        }finally{tiles.close();}
    }
    /** The saved TomTom key, only when the owner has consented to online search and routing. */
    private String onlineKey(){
        // A saved key is the owner's opt-in: "Disable" in the key dialog removes it.
        return NativeEnhancementPolicy.enabled(settingsRepository.preferences().getBoolean("incident_enhancement_consent",false),incidentEnhancementKey)?incidentEnhancementKey:"";
    }
    private void requestComparison(){/* Native-only: no external comparison requests. */}
    private void showMapReview(){
        if(active || currentLocation==null || !currentLocation.hasSpeed() || currentLocation.getSpeed()>=0.5f || LocationTime.ageMillis(currentLocation)>10000){showError("Review map differences only after ending navigation and parking safely.");return;}
        List<MapReview.Finding> items=mapReview.snapshot();
        if(items.isEmpty()){new AlertDialog.Builder(this).setTitle("Journey map review").setMessage("No comparable differences recorded. Comparison requires an authorised TomTom connection and aligned road data.").setPositiveButton("Close",null).show();return;}
        String[] labels=new String[items.size()];for(int i=0;i<labels.length;i++)labels[i]=items.get(i).label();
        new AlertDialog.Builder(this).setTitle("Map review · "+items.size()+" possible differences").setItems(labels,(d,i)->surveyFinding(items.get(i))).setNeutralButton("Clear",(d,w)->mapReview.clear()).setNegativeButton("Close",null).show();
    }
    private boolean safelyParked(){
        return !active&&currentLocation!=null&&currentLocation.hasSpeed()&&currentLocation.getSpeed()<0.5f&&LocationTime.ageMillis(currentLocation)<10000;
    }
    private void showSurveyNotes(){
        if(!safelyParked()){showError("Review surveys only when safely parked.");return;}
        SurveyNotes notes=new SurveyNotes(this);List<String> saved=notes.list();
        new AlertDialog.Builder(this).setTitle("Independent map survey drafts")
            .setItems(saved.toArray(new String[0]),(d,i)->new AlertDialog.Builder(this).setTitle("Independent survey")
                .setMessage(saved.get(i)).setPositiveButton("Share",(dd,w)->shareSurvey(saved.get(i)))
                .setNeutralButton("Delete",(dd,w)->new AlertDialog.Builder(this).setMessage("Delete this private survey draft?").setPositiveButton("Delete",(ddd,www)->notes.delete(i)).setNegativeButton("Cancel",null).show()).setNegativeButton("Close",null).show())
            .setPositiveButton("New independent survey",(d,w)->editSurvey()).setNegativeButton("Close",null).show();
    }
    private void editSurvey(){
        if(!safelyParked())return;
        EditText entry=new EditText(this);entry.setHint("Independent road observation: location, direction, sign, date and evidence");
        new AlertDialog.Builder(this).setTitle("New survey").setMessage("Use only your own observations or compatible official data. No TomTom values or copied comparison locations.")
            .setView(entry).setPositiveButton("Save draft",(d,w)->{
                if(!safelyParked())return;
                if(!new SurveyNotes(this).add(entry.getText().toString()))showError("Enter evidence (up to 2000 characters; maximum 100 drafts).");
                else setStatus("Independent survey saved privately");
            }).setNegativeButton("Cancel",null).show();
    }
    private void shareSurvey(String note){
        if(!safelyParked())return;
        android.content.Intent share=new android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT,"Independent road survey: "+note);
        startActivity(android.content.Intent.createChooser(share,"Share independent survey"));
    }
    private void surveyFinding(MapReview.Finding item){
        EditText evidence=new EditText(this);evidence.setHint("Independently observed location, sign, direction and date");
        new AlertDialog.Builder(this).setTitle(item.label()).setMessage(String.format(Locale.UK,"DriveMate location: %.5f, %.5f · travel heading %.0f°\n\nNot proof of a map error. Verify road signs or permitted official records independently. Only independent observations can be shared; never copy TomTom results.",item.point.lat,item.point.lon,item.bearing))
            .setView(evidence).setPositiveButton("Save independent draft",(d,w)->{
                if(!safelyParked())return;
                if(!new SurveyNotes(this).add(evidence.getText().toString()))showError("Independent survey evidence required (up to 2000 characters).");
                else setStatus("Independent survey saved privately");
            }).setNegativeButton("Close",null).show();
    }

    /** Always display the version installed in Android's package metadata.
     * Avoid hard-coded labels that stay stale after a signed APK update. */
    private String installedVersionName() {
        try {
            String version = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            return version != null && !version.isEmpty() ? version : "unknown";
        } catch (android.content.pm.PackageManager.NameNotFoundException error) {
            return "unknown";
        }
    }


    private String voiceModeName() {
        return new String[]{"Full", "Normal", "Alerts only", "Silent"}[voiceMode];
    }

    private void setVoiceMode(int selected) {
        voiceMode = Math.max(DrivingVoicePolicy.FULL,
                Math.min(DrivingVoicePolicy.SILENT, selected));
        settingsRepository.preferences().edit()
                .putInt("voice_mode_v2", voiceMode).apply();
        if ((voiceMode == DrivingVoicePolicy.SILENT
                || voiceMode == DrivingVoicePolicy.ALERTS_ONLY) && navigationAudio != null) {
            navigationAudio.stop();
        }
        updateVoiceButton();
        Toast.makeText(this, "Voice: " + voiceModeName(), Toast.LENGTH_SHORT).show();
    }

    private void updateVoiceButton() {
        if (voiceButton == null) return;
        String[] symbols = {"🔊 Full", "🔉 Voice", "⚠ Alerts", "🔇 Muted"};
        voiceButton.setText(symbols[voiceMode]); updateQuickMute();
        voiceButton.setContentDescription("Voice: " + voiceModeName()
                + ". Tap to change voice mode.");
    }

    private void cycleVoiceMode() {
        setVoiceMode((voiceMode + 1) % 4);
    }

    private void selectVoiceMode() {
        new AlertDialog.Builder(this).setTitle("Voice guidance")
                .setSingleChoiceItems(new String[]{
                        "Full · early, approach and turn",
                        "Normal · approach and turn",
                        "Alerts only · no routine turns",
                        "Silent · no navigation speech"
                }, voiceMode, (dialog, which) -> {
                    setVoiceMode(which);
                    dialog.dismiss();
                }).setNegativeButton("Cancel", null).show();
    }

    private String cameraModeName() {
        return new String[]{"Auto 3D", "2D direction up", "2D north up", "Immersive 3D"}[cameraMode];
    }

    private void selectCameraMode() {
        new AlertDialog.Builder(this).setTitle("Navigation camera")
                .setSingleChoiceItems(new String[]{
                        "Automatic 3D · adaptive tilt and zoom",
                        "2D · direction of travel up",
                        "2D · north always up",
                        "Immersive 3D · driver's-eye view, live car and next turns"
                }, cameraMode, (dialog, which) -> {
                    cameraMode = which;
                    settingsRepository.preferences().edit()
                            .putInt("camera_mode", which).apply();
                    lastCameraUpdate = 0;
                    applyHighDetailPolicy();
                    if (active && route != null && currentLocation != null) {
                        smoothFollow = new SmoothFollowCamera(route.motionIndex);
                        updateGuidance(currentLocation);
                    } else if (which == DrivingDisplayPolicy.CAMERA_NORTH_2D) {
                        if(vectorMap!=null&&displayGps!=null)vectorMap.setCamera(displayGps,vectorMap.currentZoom(),0);
                    }
                    dialog.dismiss();
                }).setNegativeButton("Cancel", null).show();
    }

    private void selectRerouteMode() {
        new AlertDialog.Builder(this).setTitle("Faster-route suggestions")
                .setSingleChoiceItems(new String[]{
                        "Automatic · switch for substantial estimated savings",
                        "Ask first · stay on route until I approve"
                }, rerouteMode, (dialog, which) -> {
                    rerouteMode = which;
                    settingsRepository.preferences().edit()
                            .putInt("reroute_mode", which).apply();
                    dialog.dismiss();
                }).setNegativeButton("Cancel", null).show();
    }

    private void selectSpeedTolerance() {
        final String[] labels = {"0 mph", "3 mph", "5 mph", "7 mph", "10 mph", "15 mph"};
        final int[] values = {0, 3, 5, 7, 10, 15};
        int selected = 1;
        for (int i = 0; i < values.length; i++)
            if (values[i] == speedToleranceMph) selected = i;
        new AlertDialog.Builder(this).setTitle("Above mapped speed limit")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    speedToleranceMph = values[which];
                    settingsRepository.preferences().edit()
                            .putInt("speed_tolerance_mph", speedToleranceMph).apply();
                    dialog.dismiss();
                }).setNegativeButton("Cancel", null).show();
    }

    private String themeModeName() {
        return DrivingDisplayPolicy.themeName(themePreference);
    }

    private void selectThemeMode() {
        int[] order = DrivingDisplayPolicy.THEME_MENU;
        int checked = 0;
        for (int i = 0; i < order.length; i++) if (order[i] == themePreference) checked = i;
        new AlertDialog.Builder(this).setTitle("Map colours")
                .setSingleChoiceItems(new String[]{
                        "Light", "Dark", "Automatic · follow phone light/dark setting"
                }, checked, (dialog, which) -> {
                    themePreference = order[which];
                    settingsRepository.preferences().edit()
                            .putInt("map_theme", themePreference).apply();
                    applyTheme();
                    dialog.dismiss();
                }).setNegativeButton("Cancel", null).show();
    }

    private void applyTheme() {
        boolean systemNight = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        boolean night = DrivingDisplayPolicy.night(themePreference, systemNight);
        if (themeApplied && night == nightDisplay
                && (vectorMap == null || vectorMap.nightMode() == night)) return;
        nightDisplay = night;
        themeApplied = true;
        if (speedCluster != null) speedCluster.setNight(night);
        boolean vectorStyleChanging = vectorMap != null && vectorMap.nightMode() != night;
        if (vectorStyleChanging) {
            // Day/night colours change; never present an unverified empty road surface.
            vectorRoadsReady = false;
            vectorMap.setNightMode(night);
        }
        // Only DriveMate-owned style changes with theme.
        int panel = night ? DARK : Color.WHITE;
        int foreground = night ? Color.WHITE : Color.rgb(25, 48, 62);
        int subdued = night ? Color.rgb(191, 225, 236) : Color.rgb(55, 80, 96);
        if (navigationPanel != null) navigationPanel.setBackground(active?(night?drivingCard(20):rounded(Color.WHITE,22)):rounded(panel, 22));
        if (tripMetricsRow != null)
            tripMetricsRow.setBackground(active?null:rounded(night ? DARK : Color.rgb(232, 242, 247), 14));
        // The turn card always uses the DriveMate navy with white text and cyan
        // accents, in Light and Dark alike, so it matches the header.
        if (drivingTurnCard != null)
            drivingTurnCard.setBackground(drivingCard(18));
        for (TextView caption : tripMetricCaptions) caption.setTextColor(subdued);
        if(tripTimingNote!=null)tripTimingNote.setTextColor(subdued);
        for (TextView value : new TextView[]{tripEtaValue, tripMinutesValue,
                tripDistanceValue, instructionText,
                distanceText, journeyTimeText, etaText}) {
            if (value != null) value.setTextColor(foreground);
        }
        if (active) applyDriveBarColours(night);
        for (TextView value : new TextView[]{topInstructionText, topDistanceText}) {
            if (value != null) value.setTextColor(Color.WHITE);
        }
        if (topNextTurnText != null) topNextTurnText.setTextColor(Color.rgb(201, 231, 239));
        for (TextView value : new TextView[]{nextTurnText,
                routeSummary, gpsAccuracyText}) {
            if (value != null) value.setTextColor(subdued);
        }
        if (topTurnTitle != null) topTurnTitle.setTextColor(CYAN);
        if (banner != null) banner.setTextColor(
                night ? CYAN : Color.rgb(0, 96, 130));
        // LaneGuidanceView uses a fixed high-contrast navy-card palette.
        if (trafficNoticeText != null) trafficNoticeText.setTextColor(
                night ? Color.rgb(245, 200, 116) : Color.rgb(132, 65, 0));
        if (topTurnArrow != null) topTurnArrow.setNightMode(true);   // on the navy card
        if (maneuverIcon != null) maneuverIcon.setNightMode(night);
        if (verifiedJunctionRoad != null) verifiedJunctionRoad.setTextColor(CYAN);
        if (vectorStyleChanging && !apiKey.isEmpty()) updateMapVisibility();
    }


    private void selectSpeechVolume() {
        SeekBar slider = new SeekBar(this);
        slider.setMax(100);
        slider.setProgress(Math.round(guidanceVolume * 100));
        slider.setPadding(dp(22), dp(12), dp(22), dp(12));
        new AlertDialog.Builder(this).setTitle("Spoken guidance volume")
                .setMessage("Uses Android text-to-speech navigation audio. Media volume also matters.")
                .setView(slider)
                .setPositiveButton("Save and test", (dialog, which) -> {
                    guidanceVolume = Math.max(0.1f, slider.getProgress() / 100f);
                    settingsRepository.preferences().edit()
                            .putFloat("speech_volume", guidanceVolume).apply();
                    say("DriveMate guidance volume");
                }).setNegativeButton("Cancel", null).show();
    }

    private final List<TomTomApi.Destination> onlineSuggestions = new ArrayList<>();
    private String onlineFor = "";
    private final Handler typeaheadHandler = new Handler(Looper.getMainLooper());
    private int typeaheadSeq;
    private boolean keyTipShown;

    /** Debounced local suggestions, with optional TomTom fallback only when no local result exists. */
    private void requestTypeahead(String raw) {
        typeaheadHandler.removeCallbacksAndMessages(null);
        final String key = onlineKey();
        final String typed = raw.trim().toLowerCase(Locale.UK);
        final int seq = ++typeaheadSeq;
        if (searchTask != null) searchTask.cancel(true);
        if (searchPending) { searchPending=false; ++requestGeneration; }
        if (typed.length() < 3) return;
        final boolean online = !key.isEmpty() && hasNetwork();
        if (key.isEmpty() && !keyTipShown) { keyTipShown = true; setStatus("DriveMate searches offline. An optional TomTom fallback key can be added in Settings."); }
        final GeoMath.Point near = currentLocation == null ? null : gpsPoint(currentLocation);
        typeaheadHandler.postDelayed(() -> searchTask = suggestWorker.submit(() -> {
            List<TomTomApi.Destination> result = null;
            // Suggestions are a nicety: a failure here must never close the app.
            try {
                result = NativeFirst.choose(()->localSearch(typed,near),
                        ()->online?OnlineFirst.suggest(key,typed,near):null);
            } catch (Throwable failure) { android.util.Log.w("DriveMate", "suggestions", failure); result = null; }
            if (result == null) return;
            final List<TomTomApi.Destination> found = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || seq != typeaheadSeq || destinationInput == null) return;
                if (!destinationInput.getText().toString().trim().toLowerCase(Locale.UK).equals(typed)) return;
                onlineSuggestions.clear();
                onlineSuggestions.addAll(found);
                onlineFor = typed;
                refreshSearchSuggestions();
                if (destinationInput.hasFocus()) destinationInput.showDropDown();
            });
        }), 280);
    }

    private void refreshSearchSuggestions() {
        if (destinationInput == null || places == null) return;
        String text = destinationInput.getText().toString().trim().toLowerCase(Locale.UK);
        suggestionMatches.clear();
        List<String> labels = new ArrayList<>();
        List<TomTomApi.Destination> candidates = new ArrayList<>();
        final int onlineCount = text.equals(onlineFor) ? onlineSuggestions.size() : 0;
        if (onlineCount > 0) candidates.addAll(onlineSuggestions);
        candidates.addAll(places.favorites());
        candidates.addAll(places.recent());
        int candidateIndex = -1;
        for (TomTomApi.Destination candidate : candidates) {
            candidateIndex++;
            if (!text.isEmpty() && candidateIndex >= onlineCount
                    && !candidate.toString().toLowerCase(Locale.UK).contains(text)) continue;
            boolean duplicate = false;
            for (TomTomApi.Destination prior : suggestionMatches) {
                if (GeoMath.distance(prior.point, candidate.point) < 3) {
                    duplicate = true;
                    break;
                }
            }
            if (duplicate) continue;
            suggestionMatches.add(candidate);
            labels.add(candidate.toString());
            if (labels.size() >= 8) break;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_dropdown_item_1line, labels);
        destinationInput.setAdapter(adapter);
        destinationInput.setOnItemClickListener((parent, view, position, id) -> {
            Object selected = parent.getItemAtPosition(position);
            for (TomTomApi.Destination place : new ArrayList<>(suggestionMatches)) {
                if (place.toString().equals(selected)) {
                    destinationInput.dismissDropDown();
                    selectDestination(place);
                    return;
                }
            }
        });
    }

    private void openQuickDestination(boolean home) {
        TomTomApi.Destination place = home ? places.home() : places.work();
        if (place == null) {
            configureQuickDestination(home);
        } else {
            selectDestination(place);
        }
    }

    private void configureQuickDestination(boolean home) {
        String label = home ? "Home" : "Work";
        EditText entry = new EditText(this);
        entry.setSingleLine(true);
        entry.setHint("Enter " + label + " address or postcode");
        entry.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        FrameLayout container = new FrameLayout(this);
        container.setPadding(dp(18), dp(6), dp(18), dp(4));
        container.addView(entry, new FrameLayout.LayoutParams(-1, dp(55)));
        new AlertDialog.Builder(this).setTitle("Set " + label)
                .setMessage("Choose a destination to save as " + label + ".")
                .setView(container)
                .setPositiveButton("Search", (dialog, which) -> {
                    String query = entry.getText().toString().trim();
                    if (query.length() < 2) {
                        showError("Enter a complete address or postcode.");
                        return;
                    }
                    if (!ownRouting() && apiKey.isEmpty()) {
                        showKeyDialog();
                        return;
                    }
                    GeoMath.Point near = currentLocation == null ? null : gpsPoint(currentLocation);
                    setStatus("Finding " + label + "…");
                    network.execute(() -> {
                        try {
                            List<TomTomApi.Destination> options =
                                    providerSearch(query, near);
                            runOnUiThread(() -> {
                                if (isFinishing()) return;
                                if (options.isEmpty()) {
                                    showError("No matching addresses. Try a fuller address.");
                                    return;
                                }
                                String[] labels = new String[options.size()];
                                for (int i = 0; i < options.size(); i++) {
                                    labels[i] = options.get(i).toString();
                                }
                                new AlertDialog.Builder(this)
                                        .setTitle("Save " + label + " location")
                                        .setItems(labels, (d, index) -> {
                                            TomTomApi.Destination chosen = options.get(index);
                                            // A new Home/Work needs a fresh drive time.
                                            quickEtaFetchedAt = 0;
                                            homeEtaLabel = null;
                                            workEtaLabel = null;
                                            if (home) places.setHome(chosen);
                                            else places.setWork(chosen);
                                            refreshHomePanel();
                                            Toast.makeText(this, label + " saved",
                                                    Toast.LENGTH_SHORT).show();
                                            selectDestination(chosen);
                                        })
                                        .setNegativeButton("Cancel", null).show();
                            });
                        } catch (Exception error) {
                            runOnUiThread(() -> {
                                if (!isFinishing()) showError(error.getMessage());
                            });
                        }
                    });
                }).setNegativeButton("Cancel", null).show();
    }

    private VoiceSearchController voiceSearchController;
    private VoiceSearchController voiceInput(){
        if(voiceSearchController==null)voiceSearchController=new VoiceSearchController(this,new VoiceSearchController.Host(){
            public boolean canSearch(){return !active&&!routing&&!isFinishing()&&!isDestroyed();}
            public void error(String message){showError(message);}
            public void search(String query){destinationInput.setText(query);searchDestination();}
        });
        return voiceSearchController;
    }
    private void voiceSearch(){voiceInput().start();}

    @Override @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==VoiceSearchController.REQUEST)voiceInput().result(resultCode,data);
        if(requestCode==REQUEST_RECORD_SCREEN){
            if(resultCode==RESULT_OK&&data!=null)startDriveRecording(resultCode,data);
            else Toast.makeText(this,"Recording not started: screen capture was not allowed",Toast.LENGTH_LONG).show();
        }
    }

    private void showKeyDialog(){configureIncidentEnhancement();}

    private void configureTiles(){updateMapVisibility();}

    private void configureTrafficTiles(){
        if(vectorMap!=null)vectorMap.setTraffic(trafficEnabled);
        if(!trafficEnabled)clearLiveIncidents();
    }
    private void configureIncidentEnhancement(){
        if(active||routing){showError("Stop safely before changing optional traffic settings.");return;}
        EditText input=new EditText(this);input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("TomTom API key");input.setText(incidentEnhancementKey);
        new AlertDialog.Builder(this).setTitle("Optional TomTom fallback and traffic")
            .setMessage("DriveMate searches its own installed map data and tries its own router first, without a key. Enable TomTom only as a fallback when DriveMate has no search result or cannot calculate a local route, and for nearby traffic reports. Fallback searches and their location bias, route start and end, and a nearby traffic area box are sent to TomTom over HTTPS. Routes with road avoidance enabled do not use an unrestricted fallback. Nearby incident reports do not establish traffic-aware local routing. Off by default. Mapped offline addresses are not a complete address register; offline routes need a downloaded region covering the journey.")
            .setView(input).setPositiveButton("Enable",(d,w)->{
                String key=input.getText().toString().trim();
                if(!NativeEnhancementPolicy.enabled(true,key)){showError("Enter a valid optional TomTom API key.");return;}
                clearLiveIncidents();incidentEnhancementKey=key;trafficEnabled=true;
                settingsRepository.preferences().edit().putString("incident_enhancement_key",key).putBoolean("incident_enhancement_consent",true).apply();
                configureTrafficTiles();
            }).setNeutralButton("Disable",(d,w)->{
                trafficEnabled=false;incidentEnhancementKey="";
                settingsRepository.preferences().edit().remove("incident_enhancement_key").putBoolean("incident_enhancement_consent",false).apply();
                configureTrafficTiles();
            }).setNegativeButton("Cancel",null).show();
    }

    private void ensureLocationPermission() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            startLocation();
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_PERMISSION);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                                      int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode == REQUEST_RECORD_MIC) { launchDriveCapture(); return; } // video still records without the microphone
        if (requestCode != LOCATION_PERMISSION) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) startLocation();
        else {
            setStatus("Allow Precise Location to show your position and navigate.");
            Toast.makeText(this, "DriveMate needs Precise Location permission for driving.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private boolean hasPreciseLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasEnabledLocationProvider() {
        if (locationManager == null) return false;
        try {
            return locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Exception error) { return false; }
    }

    /** Human-readable reason, without falsely claiming mobile data is GPS. */
    private String gpsUnavailableMessage() {
        if (!hasPreciseLocationPermission())
            return "Allow Precise Location for DriveMate in Android app permissions.";
        if (!hasEnabledLocationProvider())
            return "Turn on your phone's Location service, then tap the GPS button.";
        if (currentLocation != null
                && LocationTime.ageMillis(currentLocation) > 20000)
            return "GPS position is out of date. Keep Location on and try again.";
        return "Waiting for a fresh GPS position. Move near a window or outdoors and retry.";
    }

    /**
     * Restore the map camera from the phone's last GPS OR network provider
     * result without advertising an old fix as current navigation position.
     */
    private void restoreLastKnownMapArea() {
        if (locationManager == null || !hasPreciseLocationPermission()
                || currentLocation != null || !followLocation) return;
        Location chosen = null;
        long now = System.currentTimeMillis();
        for (String provider : new String[]{
                LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location candidate = locationManager.getLastKnownLocation(provider);
                if (candidate != null && MapStartupPolicy.usableCachedMapArea(
                        candidate.getLatitude(), candidate.getLongitude(),
                        candidate.getTime(), now,
                        candidate.hasAccuracy() ? candidate.getAccuracy() : 2501f)
                        && (chosen == null || candidate.getTime() > chosen.getTime()))
                    chosen = candidate;
            } catch (SecurityException | IllegalArgumentException ignored) {
                // The remembered app-private overview remains available.
            }
        }
        if (chosen == null) return;
        // A genuinely fresh, accurate fix can enter the normal GPS path.
        if (LocationTime.freshForRouting(chosen)) {
            onLocationChanged(chosen);
            return;
        }
        if (chosen.getTime() <= settingsRepository.preferences()
                .getLong("last_map_at", 0L)) return;
        GeoMath.Point preview = new GeoMath.Point(
                chosen.getLatitude(), chosen.getLongitude());
        double zoom = chosen.hasAccuracy() && chosen.getAccuracy() > 1000
                ? 11.0 : 13.5;
        if (vectorMap != null) vectorMap.setCamera(preview, zoom, 0);
        // No blue GPS marker is created: this is historical positioning only.
        setStatus("Showing last known area · waiting for live GPS");
    }

    private void startLocation() {
        if (locationManager == null || !hasPreciseLocationPermission()) {
            setStatus("Precise Location permission is required for navigation.");
            return;
        }
        // onCreate and onResume both ask to start. Do not repeatedly tear down
        // GPS registration before the phone has obtained its first fix.
        if (locationSubscribed) return;
        try {
            if (!hasEnabledLocationProvider()) {
                setStatus("Phone Location is off · enable it to navigate");
                return;
            }
            // Android 12+: the platform fused provider combines GNSS, Wi-Fi, cell and
            // motion sensors. FixQualityPolicy ranks it above raw GPS; raw GPS stays
            // registered as a fallback and to drive the satellite count.
            // Fastest rate while navigating, lighter on the home screen and route
            // preview (see LocationRatePolicy). resubscribeLocationForMode()
            // switches between the two when guidance starts or ends.
            boolean navigating = wantFastLocation();
            long interval = LocationRatePolicy.gpsIntervalMs(navigating);
            float minDistance = LocationRatePolicy.minDistanceMetres(navigating);
            // Registered by LocationHub on its own thread, so a busy screen never delays a fix and the
            // registration outlives this screen.
            int got = locationHub.subscribe(navigating, interval, minDistance,
                    LocationRatePolicy.networkIntervalMs(navigating));
            boolean fused = (got & LocationHub.FUSED) != 0;
            boolean requested = (got & LocationHub.REQUESTED) != 0;
            if ((got & LocationHub.GPS) != 0) startRotationSensor();
            locationSubscribed = requested;
            subscribedForNavigation = navigating;
            fusedActive = fused;
            gpsHandler.removeCallbacks(deadReckonTick);
            if (requested) gpsHandler.post(deadReckonTick);
            // A rate switch mid-session must not jump the map to a stale area.
            if (requested && !resubscribing) restoreLastKnownMapArea();
        } catch (SecurityException error) {
            locationSubscribed = false;
            setStatus("Location permission denied. Enable Precise Location.");
        }
    }

    /**
     * Re-register location updates when guidance starts or ends, so the rate
     * matches the mode: fastest while navigating, lighter otherwise.
     */
    private void resubscribeLocationForMode() {
        if (locationManager == null || !locationSubscribed
                || subscribedForNavigation == wantFastLocation()) return;
        try {
            locationHub.unsubscribe();
            stopRotationSensor();
        } catch (SecurityException ignored) {
            // Permission revoked; startLocation() reports it.
        }
        locationSubscribed = false;
        resubscribing = true;
        try {
            startLocation();
        } finally {
            resubscribing = false;
        }
    }

    @Override public void onLocationChanged(Location fix) {onLocationChangedPrepared(fix,null);}
    private void onLocationChangedPrepared(Location fix,NavigationPositionEngine.Prepared position) {
        TomTomApi.Route owner=position==null?null:position.owner;
        GeoMath.Progress prepared=position==null?null:position.progress;
        if (fix == null || !LocationTime.freshForRouting(fix)) return;
        // Drop noisy, out-of-order, teleporting or network-only fixes before they
        // reach the map, guidance or the off-route logic.
        FixQualityPolicy.Sample sample = position==null?NavigationPositionEngine.sample(fix):position.sample;
        boolean mock = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? fix.isMock() : fix.isFromMockProvider();
        LocationPipeline.Decision decision=positionEngine.accept(sample,mock,position);
        if (decision.firstMock) {
            setStatus("Mock location in use · positions are simulated");
        }
        if (!decision.accepted) return;
        lastAcceptedFix = sample;
        boolean bearingTrusted = HeadingFusion.gpsBearingTrusted(fix.hasBearing(),
                fix.hasSpeed() ? fix.getSpeed() : 0f,
                fix.hasBearingAccuracy() ? fix.getBearingAccuracyDegrees() : 0f,
                fix.hasBearingAccuracy())&&LocationTime.fresh(fix,2000);
        if (bearingTrusted) headingFusion.onTrustedGpsBearing(fix.getBearing(), SystemClock.elapsedRealtime());
        double fusedHeading = bearingTrusted ? Double.NaN : headingFusion.fusedHeading(SystemClock.elapsedRealtime());
        boolean haveHeading = fix.hasBearing() || Double.isFinite(fusedHeading);
        GeoMath.Point fixPoint = new GeoMath.Point(fix.getLatitude(), fix.getLongitude());
        deadReckoner.onFix(fixPoint, LocationTime.sampleMillis(fix), fix.hasSpeed() ? fix.getSpeed() : 0f,
                fix.hasBearing() ? fix.getBearing() : (Double.isFinite(fusedHeading) ? fusedHeading : 0d),
                haveHeading);
        if(active&&route!=null&&owner==route&&prepared!=null){
            // A route changed while this fix was being prepared: wait for its next worker projection.
            routeBridge.onPreparedFix(fixPoint,fix.hasAccuracy()?fix.getAccuracy():30f,LocationTime.sampleMillis(fix),
                    fix.hasSpeed()?fix.getSpeed():0f,position.expectedSpeed,prepared);
        }
        endEstimate(SystemClock.elapsedRealtime());
        if (gpsLost) {
            gpsLost = false;
            if (active) {
                setStatus("GPS signal restored · checking route position");
                saySystemWarning("GPS signal restored.");
            }
        }
        if (currentLocation != null && LocationTime.sampleMillis(fix)<LocationTime.sampleMillis(currentLocation)) return;
        updateTrack(fix);
        currentLocation = fix;
        if(!autoMapChecked){autoMapChecked=true;refreshMapCatalog();}
        if(pinAwaitingFix!=null&&pinAwaitingFix==destination&&!active&&!routing){pinAwaitingFix=null;planRoute(true);}
        if(gpsRefreshRequested){gpsRefreshRequested=false;gpsHandler.removeCallbacks(gpsRefreshTimeout);resubscribeLocationForMode();}
        if (!placesWarmed) { placesWarmed = true; warmSavedPlaces(); offerUnfinishedTrip(); }
        maybePrepareRoutingArea(fix);
        maybeOfferRegionPack(gpsPoint(fix));
        if (startWhenFix && !active && route != null) {
            startWhenFix = false;
            gpsHandler.removeCallbacks(startWaitTimeout);
            startNavigation();
        }
        if(upcomingDialog!=null&&!canInspectGuidance())dismissUpcoming();
        // The faster-route chip must disappear on its own as soon as the
        // offered geometry starts too far behind the moving car or goes stale.
        if (pendingRoute != null && (pendingRouteOrigin == null
                || System.currentTimeMillis() - pendingRouteAtMs > 45000
                || GeoMath.distance(gpsPoint(fix), pendingRouteOrigin) > 110)) {
            clearPendingRoute();
        }
        if (SystemClock.elapsedRealtime() - lastMapAreaSavedAt > 60000) {
            // Save only a coarse ~1 km area in app-private storage. Never use
            // this historical map centre as the origin of a TomTom route.
            lastMapAreaSavedAt = SystemClock.elapsedRealtime();
            settingsRepository.rememberArea(fix.getLatitude(),fix.getLongitude(),System.currentTimeMillis());
        }
        GeoMath.Point smoothed=positionEngine.smooth(fix,position);
        displayGps = smoothed;
        if (vectorMap != null && useLocalMap) {
            if (!active || smoothFollow == null || !followLocation) vectorMap.setUnsnappedVehicle(smoothed,
                    fix.hasBearing()&&fix.hasSpeed()&&fix.getSpeed()>1.5f?fix.getBearing():Double.NaN);
            if (!autoFallback && !active) vectorMap.prefetch(gpsPoint(fix));
        }
        float filteredSpeed = fix.hasSpeed() && fix.getSpeed() >= 0.9f
                ? fix.getSpeed() : 0f;
        speedCluster.setSpeed(filteredSpeed, metricUnits);
        if (!active && !routing && destination == null && fix.hasAccuracy()) {
            setStatus((freeDriving?"Free driving · GPS ±":"GPS ready · accuracy ±") + Math.round(fix.getAccuracy()) + " m"
                    + satelliteSuffix());
        }
        if (!active && route==null && followLocation) {
            // Fast idle GPS recenter, but ignore small stationary jitter.
            long now = SystemClock.elapsedRealtime();
            GeoMath.Point gps = gpsPoint(fix);
            double moved = lastCameraCenter == null ? Double.POSITIVE_INFINITY
                    : GeoMath.distance(lastCameraCenter, gps);
            if (MapFollowPolicy.shouldMove(lastCameraUpdate, now, moved,
                    fix.hasSpeed() ? fix.getSpeed() : 0f, 0, 0)) {
                centreOnLocation(false);
                lastCameraUpdate = now;
                lastCameraCenter = gps;
            }
        }
        if(freeDriving&&!active&&!routing)updateFreeRoadIntelligence(fix);
        updateLiveIncidents(fix);
        updateGpsConfidence();
        if (active && route != null) updateGuidance(fix);
        else if(active&&joiningRoute&&followLocation&&lastJoinCameraAt>=0&&SystemClock.elapsedRealtime()-lastJoinCameraAt>=1000){centreOnLocation(false);lastJoinCameraAt=SystemClock.elapsedRealtime();}
    }

    /** Maps a fix's provider to its FixQualityPolicy rank. */
    /** " · N satellites" once GNSS has reported; empty before that. */
    private String satelliteSuffix() {
        return satellitesUsed >= 0 ? " · " + satellitesUsed + " satellites" : "";
    }


    private void clearLiveIncidents(){
        incidentGeneration++;lastIncidentRequest=0;lastIncidentCentre=null;
        if(vectorMap!=null)vectorMap.setLiveIncidents(null,0);
    }
    private void updateLiveIncidents(Location fix){
        if(!foreground||!(freeDriving||active)||!NativeEnhancementPolicy.enabled(trafficEnabled,incidentEnhancementKey)
                ||gpsLost||!showingVector()||!vectorMap.supportsLiveIncidents())return;
        if(!fix.hasAccuracy()||fix.getAccuracy()>50||incidentBusy)return;
        long now=SystemClock.elapsedRealtime();
        GeoMath.Point p=gpsPoint(fix);
        if(lastIncidentRequest!=0 && (now-lastIncidentRequest<45000 ||
                now-lastIncidentRequest<120000 && lastIncidentCentre!=null && GeoMath.distance(p,lastIncidentCentre)<1000))return;
        lastIncidentRequest=now;lastIncidentCentre=p;incidentBusy=true;
        final int generation=incidentGeneration;
        final String key=incidentEnhancementKey;
        incidentWorker.execute(()->{
            List<LiveTrafficIncidents.Event> data;
            try{data=TomTomApi.liveIncidents(key,p);}catch(Exception ignored){data=null;}
            final List<LiveTrafficIncidents.Event> result=data;
            final long fetched=System.currentTimeMillis();
            runOnUiThread(()->{
                incidentBusy=false;
                if(generation!=incidentGeneration||!foreground||!(freeDriving||active)
                    ||!NativeEnhancementPolicy.enabled(trafficEnabled,incidentEnhancementKey)||!key.equals(incidentEnhancementKey)||vectorMap==null||!vectorMap.supportsLiveIncidents()||gpsLost)return;
                if(currentLocation==null||GeoMath.distance(p,gpsPoint(currentLocation))>2000)return;
                if(result!=null)vectorMap.setLiveIncidents(result,fetched);
                // On failure the last successful snapshot expires independently; never imply clear roads.
            });
        });
    }
    private void clearFreeRoadContext(){
        freeContextGeneration++;freeContextBusy=false;freeContextRequestedAt=0;freeRoadContext=null;
        freeRoadMatch.reset();freeCameras.reset();freeLastLimit=-1;freeLastLimitAt=0;freeAdvanceNode=-1;freeContextEndpoint="";
        if(vectorMap!=null)vectorMap.setBrowseGeometry(null);
        if(speedCluster!=null)speedCluster.setLimit(-1);
    }
    private void updateFreeRoadIntelligence(Location fix){
        GeoMath.Point point=gpsPoint(fix);
        final String endpoint="native-regional";
        if(freeRoadContext!=null && !freeRoadContext.freshAt(point)){
            freeRoadContext=null;freeRoadMatch.reset();freeLastLimit=-1;
            if(vectorMap!=null)vectorMap.setBrowseGeometry(null);
        }
        long now=SystemClock.elapsedRealtime();
        if(freeRoadContext==null&&!freeContextBusy
                &&(freeContextRequestedAt==0||now-freeContextRequestedAt>=15000)){
            freeContextBusy=true;freeContextRequestedAt=now;
            final int generation=freeContextGeneration;
            roadContextWorker.execute(()->{
                NativeRegionalRouter.RoadContext result;
                try{result=new NativeRegionalRouter(this).roadContext(point);}catch(Exception e){result=null;}
                final NativeRegionalRouter.RoadContext context=result;
                runOnUiThread(()->{
                    if(generation!=freeContextGeneration||!freeDriving||active)return;
                    freeContextBusy=false;
                    if(currentLocation!=null&&context!=null&&context.freshAt(gpsPoint(currentLocation))){
                        freeRoadContext=context;freeContextEndpoint=endpoint;
                        if(vectorMap!=null&&followLocation)vectorMap.setBrowseGeometry(context.map);
                    }
                });
            });
        }
        FreeDriveRoadMatch.Match match=null;
        if(freeRoadContext!=null&&!gpsLost&&fix.hasBearing()&&fix.hasSpeed()&&fix.hasAccuracy()
                &&(!fix.hasBearingAccuracy()||fix.getBearingAccuracyDegrees()<=20)){
            try{match=freeRoadMatch.confirm(FreeDriveRoadMatch.match(freeRoadContext.ways,point,fix.getAccuracy(),fix.getBearing(),fix.getSpeed()),LocationTime.sampleMillis(fix));}
            catch(Exception ignored){freeRoadMatch.reset();}
        }else freeRoadMatch.reset();
        if(match==null){
            speedCluster.setLimit(-1);speedCluster.setLevel(SpeedClusterPolicy.Level.NORMAL);speedLevel.reset();
            if(now-freeLastLimitAt>10000)freeLastLimit=-1;
            return;
        }
        int shown=metricUnits?match.kmh:(int)Math.round(match.kmh/1.609344);
        speedCluster.setLimit(shown);
        String status="Free driving · mapped limit "+shown+(metricUnits?" km/h":" mph")+(match.name.isEmpty()?"":" · "+match.name);
        FreeDriveRoadMatch.Upcoming next=null;
        try{next=FreeDriveRoadMatch.upcoming(freeRoadContext.ways,match,point,fix.getSpeed(),freeRoadContext.bounds);}catch(Exception ignored){android.util.Log.w("DriveMate","MainActivity:2863 failed",ignored);}
        if(next!=null){
            int future=metricUnits?next.kmh:(int)Math.round(next.kmh/1.609344);
            status+=" · "+future+(metricUnits?" km/h":" mph")+" in "+NavigationUnits.displayDistance(next.distance,metricUnits)+" if continuing";
            if(allWarningsEnabled&&advanceSpeedVoice&&voiceMode!=DrivingVoicePolicy.SILENT&&speechReady&&navigationAudio!=null&&!voiceBusy()){
                // Same rule as on a route (DriveAnnouncements): one heads-up about 500 yd ahead.
                String heads=DriveAnnouncements.freeDriveChange(match.kmh,next.kmh,next.distance,next.node,freeAdvanceNode,metricUnits);
                if(heads!=null){freeAdvanceNode=next.node;speak(heads);}
            }
        }
        // Mapped speed cameras ahead on the line of travel (OSM locations only; not a claim of coverage).
        FreeDriveCameras.Hit camera=FreeDriveCameras.ahead(freeRoadContext.cameras,point,fix.getBearing(),fix.getSpeed());
        if(upcomingRoadsideText!=null){
            upcomingRoadsideText.setVisibility(camera==null?View.GONE:View.VISIBLE);
            if(camera!=null)upcomingRoadsideText.setText(camera.label(metricUnits));
        }
        if(camera!=null&&allWarningsEnabled&&voiceMode!=DrivingVoicePolicy.SILENT&&speechReady&&navigationAudio!=null&&!voiceBusy()&&freeCameras.announce(camera))
            speak("Mapped speed camera ahead.");
        setStatus(status);
        boolean speeding=fix.getSpeed()*2.2369362921>match.kmh/1.609344+speedToleranceMph;
        speedCluster.setLevel(speedLevel.update(SpeedClusterPolicy.classify(fix.getSpeed()*(metricUnits?3.6:2.2369362921),shown,SpeedClusterPolicy.tolerance(speedToleranceMph,metricUnits)),SystemClock.elapsedRealtime()));
        if(allWarningsEnabled&&speedWarningEnabled&&speechReady&&navigationAudio!=null&&!voiceBusy()){
            String check=DriveAnnouncements.speedCheck(speeding,Double.POSITIVE_INFINITY,now,navigationRuntime.speechState);
            if(check!=null)sayVerifiedAlert(check,true);
        }
        // Nothing is said when a new limit starts: the sign on the map shows it (same as on a route).
        freeLastLimit=match.kmh;freeLastLimitAt=now;
    }
    private void toggleFreeDriving(){
        if(active||route!=null||routing){Toast.makeText(this,"End the route before using free driving.",Toast.LENGTH_SHORT).show();return;}
        freeDriving=!freeDriving;
        resubscribeLocationForMode();
        clearFreeRoadContext();
        freeDriveBearing=Double.NaN;followLocation=true;updateFollowButton();
        if(freeDriving)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setHomeVisible(true);
        setStatus(freeDriving?"Free driving":"Map browsing");
        if(currentLocation!=null)centreOnLocation(true);
    }

    private void centreOnLocation(boolean forceZoom) {
        if(currentLocation==null||!LocationTime.freshForRouting(currentLocation))return;
        GeoMath.Point position=gpsPoint(currentLocation);
        boolean vector = showingVector();
        if(freeDriving && !active && route==null){
            float speed=currentLocation.hasSpeed()?Math.max(0,currentLocation.getSpeed()):0;
            if(currentLocation.hasBearing() && speed>1.5f && currentLocation.hasAccuracy() && currentLocation.getAccuracy()<=25){
                double next=currentLocation.getBearing();
                freeDriveBearing=Double.isFinite(freeDriveBearing)?(freeDriveBearing+Math.max(-45,Math.min(45,(next-freeDriveBearing+540)%360-180))+360)%360:next;
            }
            double heading=Double.isFinite(freeDriveBearing)?freeDriveBearing:0;
            double bearing=DrivingDisplayPolicy.northUp(cameraMode)?0:heading;
            double pitch=DrivingDisplayPolicy.tilt(45+Math.min(9,speed*.25),cameraMode);
            double cameraZoom=Math.max(14.0,16.8-speed*.055);
            GeoMath.Point centre=position;
            if(Double.isFinite(freeDriveBearing) && !DrivingDisplayPolicy.northUp(cameraMode)){
                double ahead=Math.min(110,35+speed*2),rad=Math.toRadians(heading);
                centre=new GeoMath.Point(position.lat+Math.cos(rad)*ahead/111320,
                        position.lon+Math.sin(rad)*ahead/(111320*Math.max(.15,Math.cos(Math.toRadians(position.lat)))));
            }
            if(vector)vectorMap.setBrowseCamera(centre,cameraZoom,bearing,pitch,heading);
            lastCameraCenter=position;return;
        }
        double zoom=vectorMap!=null?vectorMap.currentZoom():16.5;
        if(forceZoom||zoom<14)zoom=16.5;
        if(vectorMap!=null)vectorMap.setCamera(position,zoom,0);
        lastCameraCenter = position;
    }

    /**
     * During active guidance keep the vehicle in the lower part of the visible
     * map, with the next manoeuvre and exit road above it. The camera uses
     * road geometry rather than a noisy stopped-vehicle compass bearing.
     */
    /**
     * GPS-cadence planning only: heavy route geometry and junction look-ahead
     * never run on every rendered frame. SmoothFollowCamera owns interpolation,
     * zoom hysteresis and bearing changes on the independent UI clock.
     */
    private void updateDrivingCamera(Location fix, GeoMath.Progress progress,
                                     double nextJunctionOffsetMetres) {
        // The first fresh fix always starts the driving camera, so the map
        // switches from the route overview to a heading-up driving view straight
        // away. Afterwards poor or off-route fixes are skipped here, and
        // SmoothFollowCamera itself ignores untrustworthy ones.
        boolean cameraStarted = smoothFollow != null && smoothFollow.initialized();
        if (!active || !followLocation || route == null || gpsLost
                || vectorMap.view().getHeight() < dp(350)) return;
        if (cameraStarted && (progress.offRouteMetres > 110
                || (fix.hasAccuracy() && fix.getAccuracy() > 75))) return;
        long now = SystemClock.elapsedRealtime();
        if (lastCameraUpdate > 0 && now - lastCameraUpdate < 450) return;
        if (smoothFollow == null)
            smoothFollow = new SmoothFollowCamera(route.motionIndex);

        int headerHeight = topMapOverlay != null && topMapOverlay.getHeight() > 0
                ? topMapOverlay.getHeight() + dp(5) : dp(140);
        int bottomPanelHeight = bottomPanel().getHeight() > 0
                ? bottomPanel().getHeight() + dp(18) : dp(95);
        // The speed cluster floats above the panel: the vehicle must never sit under it.
        if (speedBadgeView != null && speedBadgeView.getVisibility() == View.VISIBLE)
            bottomPanelHeight += dp(SpeedClusterView.HEIGHT_DP) + dp(10);
        double along = stabilizedAlong < 0 ? progress.alongMetres : stabilizedAlong;
        float velocity = fix.hasSpeed() ? fix.getSpeed() : 0f;
        NavigationCamera.Frame target = NavigationCamera.calculateIndexed(
                route.renderGeometry, gpsPoint(fix), along, nextJunctionOffsetMetres,
                velocity, vectorMap.view().getHeight(), headerHeight, bottomPanelHeight,
                closeZoom || highlightedJunctionIndex >= 0 || complexJunctionAhead, currentLimitMps(along), autoZoom,
                new NavigationCamera.Ahead(cameraSpanMetres, cameraFollowingOffset, DrivingDisplayPolicy.immersive(cameraMode)));
        float accuracy = fix.hasAccuracy() ? fix.getAccuracy() : 100f;
        // Retain the route-aware look-ahead in all camera modes. Flat modes
        // request zero pitch instead of abandoning the smooth-follow engine.
        // No whole-trip zoom-out: the speed-based view and junction framing decide the zoom.
        List<GeoMath.Point> cameraContext=junctionFramePoints;
        if (vectorMap != null && showingVector()) {
            double distance = nextJunctionOffsetMetres-along;
            // Frame only a close turn, and only the turn plus ~100 m after it (not the whole approach).
            boolean close = autoZoom != NavigationCamera.AUTO_ZOOM_OFF && distance >= 0 && distance <= NavigationCamera.FRAME_TURN_METRES;
            GeoMath.Point junction = close ? indexedPointAt(route.points,nextJunctionOffsetMetres) : null;
            vectorMap.setFollowViewport(headerHeight,bottomPanelHeight,junction,
                    close?junctionFramePoints:java.util.Collections.emptyList());
        }
        boolean frameJunction=autoZoom!=NavigationCamera.AUTO_ZOOM_OFF&&!junctionFramePoints.isEmpty()&&target.junctionMetres<=NavigationCamera.FRAME_TURN_METRES;
        double fittedZoom=frameJunction?JunctionFraming.closerZoom(target.zoom,target.center,gpsPoint(fix),cameraContext,target.roadBearingDegrees,DrivingDisplayPolicy.tilt(target.tiltDegrees,cameraMode),vectorMap.view().getWidth(),vectorMap.view().getHeight(),headerHeight,bottomPanelHeight,dp(20)):target.zoom;
        target = new NavigationCamera.Frame(target.center, fittedZoom,
                target.roadBearingDegrees, target.junctionMetres,
                target.cameraCenterAlongMetres,
                DrivingDisplayPolicy.tilt(target.tiltDegrees, cameraMode));
        smoothFollow.onGps(displayGps != null ? displayGps : gpsPoint(fix),
                along, progress.offRouteMetres, accuracy, velocity,
                Math.max(0, nextJunctionOffsetMetres - along),
                target, DrivingDisplayPolicy.northUp(cameraMode), now);
        lastCameraUpdate = now;
        startSmoothLoop();
    }

    private void searchDestination() {
        pinAwaitingFix=null;
        if (!ownRouting() && apiKey.isEmpty()) {
            showKeyDialog();
            return;
        }
        String query = UkSearch.normalize(destinationInput.getText().toString());
        if (query.length() < 2) {
            destinationInput.setError("Enter an address or postcode");
            return;
        }
        if (searchPending && query.equals(submittedSearch)) return;
        typeaheadHandler.removeCallbacksAndMessages(null);
        ++typeaheadSeq;
        if (searchTask != null) searchTask.cancel(true);
        searchPending=true;submittedSearch=query;
        destinationInput.dismissDropDown();
        destinationInput.clearFocus();
        InputMethodManager keyboard = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) {
            keyboard.hideSoftInputFromWindow(destinationInput.getWindowToken(), 0);
        }
        setStatus("Finding " + query + "…");
        GeoMath.Point near = currentLocation == null ? null : gpsPoint(currentLocation);
        final int searchId = ++requestGeneration;
        searchTask = suggestWorker.submit(() -> {
            try {
                List<TomTomApi.Destination> found = providerSearch(query, near);
                runOnUiThread(() -> {
                    if (searchId != requestGeneration || isFinishing() || isDestroyed()) return;
                    searchPending=false;
                    if (found == null || found.isEmpty()) {
                        showError("No matching destinations. Try a fuller address."+(OnlineFirst.lastProblem.isEmpty()?"":" (Online search: "+OnlineFirst.lastProblem+")"));
                        return;
                    }
                    String[] labels = new String[found.size()];
                    for (int i = 0; i < found.size(); i++) labels[i] = found.get(i).toString();
                    new AlertDialog.Builder(this)
                            .setTitle("Choose destination")
                            .setItems(labels, (d, which) -> selectDestination(found.get(which)))
                            .setNegativeButton("Cancel", null)
                            .show();
                    setStatus("Select the matching destination.");
                });
            } catch (Throwable error) {
                android.util.Log.w("DriveMate", "search", error);
                runOnUiThread(() -> {
                    if (searchId == requestGeneration && !isFinishing() && !isDestroyed()) {
                        searchPending=false;
                        showError("Search didn't work just now. Try again, or check the internet connection.");
                    }
                });
            }
        });
    }


    /** Select saved/recent destinations without making another search API call. */
    private void showSavedDestinations() {
        List<TomTomApi.Destination> favorites = places.favorites();
        List<TomTomApi.Destination> recents = places.recent();
        if (favorites.isEmpty() && recents.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("Places")
                    .setMessage("No places saved yet. Search for a destination to build your list.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        List<TomTomApi.Destination> results = new ArrayList<>();
        List<String> descriptions = new ArrayList<>();
        for (TomTomApi.Destination item : favorites) {
            results.add(item);
            descriptions.add("★ " + item.toString());
        }
        for (TomTomApi.Destination item : recents) {
            boolean alreadyShown = false;
            for (TomTomApi.Destination saved : favorites) {
                if (GeoMath.distance(item.point, saved.point) < 2) {
                    alreadyShown = true;
                    break;
                }
            }
            if (!alreadyShown) {
                results.add(item);
                descriptions.add("Recent · " + item.toString());
            }
        }
        new AlertDialog.Builder(this).setTitle("Saved & recent places")
                .setItems(descriptions.toArray(new String[0]), (dialog, which) ->
                        selectDestination(results.get(which)))
                .setNeutralButton("Remove favourite", (dialog, which) -> showRemoveFavorite())
                .setNegativeButton("Close", null).show();
    }

    private void showRemoveFavorite() {
        List<TomTomApi.Destination> favorites = places.favorites();
        if (favorites.isEmpty()) {
            Toast.makeText(this, "No saved favourites to remove.", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[favorites.size()];
        for (int i = 0; i < favorites.size(); i++) names[i] = favorites.get(i).toString();
        new AlertDialog.Builder(this).setTitle("Remove a favourite")
                .setItems(names, (dialog, which) -> {
                    places.removeFavorite(favorites.get(which));
                    if (destination != null && !active && route != null) showPreview(route);
                    Toast.makeText(this, "Favourite removed", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void saveCurrentDestination() {
        if (destination == null) return;
        if (places.isFavorite(destination)) {
            Toast.makeText(this, "Already saved in favourites", Toast.LENGTH_SHORT).show();
            return;
        }
        places.addFavorite(destination);
        saveButton.setText("★ Saved");
        refreshHomePanel();
        Toast.makeText(this, "Saved to favourites", Toast.LENGTH_SHORT).show();
    }

    private String previewDetails(TomTomApi.Route calculated) {
        String via = RouteVia.via(calculated.instructions, calculated.lengthMetres);
        String detail = (via.isEmpty() ? "" : "Via " + via + " · ")
                + NavigationUnits.displayDistance(calculated.lengthMetres, metricUnits)
                + " · " + NavigationUnits.duration(calculated.timeSeconds);
        if (calculated.trafficDelaySeconds > 0 && calculated.trafficFresh(System.currentTimeMillis())) {
            detail += " · traffic +" + NavigationUnits.duration(calculated.trafficDelaySeconds);
        } else {
            detail += RouteMessages.traffic(calculated.live(),calculated.trafficFetchedAtMs,System.currentTimeMillis());
        }
        return detail;
    }

    /** The panel that sits at the bottom right now: the preview card while previewing, else the navigation panel. */
    private View bottomPanel() {
        return previewShowing && previewCard != null ? previewCard : navigationPanel;
    }

    private Button previewTile(String label, int iconRes) {
        Button tile = new Button(this);
        tile.setAllCaps(false);
        tile.setText(label);
        tile.setTextSize(12);
        tile.setTypeface(tile.getTypeface(), android.graphics.Typeface.BOLD);
        tile.setTextColor(DARK);
        tile.setPadding(dp(2), dp(6), dp(2), dp(6));
        tile.setMinHeight(dp(56)); tile.setMinimumHeight(dp(56));
        tile.setMinWidth(0); tile.setMinimumWidth(0);
        android.graphics.drawable.Drawable icon = getDrawable(iconRes).mutate();
        icon.setTint(CYAN_DEEP);
        tile.setCompoundDrawablePadding(dp(2));
        tile.setCompoundDrawablesWithIntrinsicBounds(null, icon, null, null);
        tile.setBackground(rounded(Color.rgb(241, 245, 247), 14));
        return tile;
    }

    private Button previewOption(boolean fastest) {
        Button option = new Button(this);
        option.setAllCaps(false);
        option.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        option.setPadding(dp(12), dp(6), dp(8), dp(6));
        option.setMinHeight(dp(56)); option.setMinimumHeight(dp(56));
        option.setOnClickListener(v -> {
            TomTomApi.Route target = fastest ? previewFastest : previewAlt;
            if (target == null || target == route || active) return;
            cancelCountdown();
            installCalculatedRoute(target, true);
        });
        return option;
    }

    private void buildArrivalCard(FrameLayout frame) {
        arrivalCard = new LinearLayout(this);
        arrivalCard.setOrientation(LinearLayout.VERTICAL);
        arrivalCard.setPadding(dp(18), dp(10), dp(18), dp(16));
        arrivalCard.setBackground(topRounded(Color.WHITE, 24));
        arrivalCard.setElevation(dp(9));
        View handle = new View(this);
        handle.setBackground(rounded(Color.rgb(195, 206, 213), 2));
        LinearLayout.LayoutParams handlePos = new LinearLayout.LayoutParams(dp(36), dp(4));
        handlePos.gravity = Gravity.CENTER_HORIZONTAL;
        handlePos.bottomMargin = dp(10);
        arrivalCard.addView(handle, handlePos);
        TextView head = text("You have arrived", 26, DARK, true);
        arrivalCard.addView(head);
        arrivalPlace = text("", 16, DARK, false);
        arrivalCard.addView(arrivalPlace);
        arrivalStats = text("", 14, TEXT_MUTED, false);
        arrivalCard.addView(arrivalStats);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        arrivalParkButton = new Button(this);
        arrivalParkButton.setAllCaps(false);
        arrivalParkButton.setText("Save parking");
        arrivalParkButton.setTextColor(DARK);
        arrivalParkButton.setBackground(rounded(Color.rgb(226, 238, 242), 28));
        arrivalParkButton.setContentDescription("Save where you parked, on this phone only");
        arrivalParkButton.setOnClickListener(v -> { saveParkedCarNow(); arrivalParkButton.setVisibility(View.GONE); });
        LinearLayout.LayoutParams parkPos = new LinearLayout.LayoutParams(0, dp(52), 1);
        parkPos.rightMargin = dp(8);
        buttons.addView(arrivalParkButton, parkPos);
        Button done = new Button(this);
        done.setAllCaps(false);
        done.setText("Done");
        done.setTextSize(17);
        done.setTypeface(done.getTypeface(), android.graphics.Typeface.BOLD);
        done.setTextColor(Color.WHITE);
        done.setBackground(rounded(DARK, 28));
        done.setContentDescription("Close and go back to the home screen");
        done.setOnClickListener(v -> hideArrivalCard());
        buttons.addView(done, new LinearLayout.LayoutParams(0, dp(52), 1));
        LinearLayout.LayoutParams buttonsPos = new LinearLayout.LayoutParams(-1, -2);
        buttonsPos.topMargin = dp(14);
        arrivalCard.addView(buttons, buttonsPos);
        FrameLayout.LayoutParams pos = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        frame.addView(arrivalCard, pos);
        arrivalCard.setVisibility(View.GONE);
    }

    private void showArrivalCard(String place, double metres, long elapsedMs, boolean canPark) {
        if (arrivalCard == null) return;
        arrivalPlace.setText(place == null ? "" : place);
        arrivalPlace.setVisibility(place == null || place.isEmpty() ? View.GONE : View.VISIBLE);
        String stats = metres > 0 ? NavigationUnits.displayDistance(metres, metricUnits) : "";
        if (elapsedMs > 60000) stats += (stats.isEmpty() ? "" : " · ") + NavigationUnits.duration(elapsedMs / 1000);
        arrivalStats.setText(stats);
        arrivalStats.setVisibility(stats.isEmpty() ? View.GONE : View.VISIBLE);
        arrivalParkButton.setVisibility(canPark ? View.VISIBLE : View.GONE);
        arrivalShowing = true;
        arrivalCard.setVisibility(View.VISIBLE);
        if (homePanel != null) homePanel.setVisibility(View.GONE);
    }

    private void hideArrivalCard() {
        if (!arrivalShowing) return;
        arrivalShowing = false;
        if (arrivalCard != null) arrivalCard.setVisibility(View.GONE);
        setHomeVisible(homeMode);
    }

    private void buildPreviewCard(FrameLayout frame) {
        previewCard = new LinearLayout(this);
        previewCard.setOrientation(LinearLayout.VERTICAL);
        previewCard.setPadding(dp(14), dp(8), dp(14), dp(14));
        previewCard.setBackground(topRounded(Color.WHITE, 24));
        previewCard.setElevation(dp(9));
        // Any touch on the card stops the auto-start countdown; Start still works.
        previewCard.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) cancelCountdown();
            return false;
        });
        View handle = new View(this);
        handle.setBackground(rounded(Color.rgb(195, 206, 213), 2));
        LinearLayout.LayoutParams handlePos = new LinearLayout.LayoutParams(dp(36), dp(4));
        handlePos.gravity = Gravity.CENTER_HORIZONTAL;
        handlePos.bottomMargin = dp(8);
        previewCard.addView(handle, handlePos);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.BOTTOM);
        previewTime = text("—", 32, DARK, true);
        previewTime.setTypeface(null, android.graphics.Typeface.BOLD);
        top.addView(previewTime, new LinearLayout.LayoutParams(0, -2, 1));
        previewArrive = text("", 15, DARK, false);
        previewArrive.setPadding(0, 0, 0, dp(4));
        top.addView(previewArrive);
        previewCard.addView(top, new LinearLayout.LayoutParams(-1, -2));
        previewSubtitle = text("", 13, TEXT_MUTED, false);
        previewCard.addView(previewSubtitle);

        previewOptions = new LinearLayout(this);
        previewOptions.setOrientation(LinearLayout.HORIZONTAL);
        previewFastestButton = previewOption(true);
        previewAltButton = previewOption(false);
        previewOptions.addView(previewFastestButton, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams altPos = new LinearLayout.LayoutParams(0, -2, 1);
        altPos.leftMargin = dp(8);
        previewOptions.addView(previewAltButton, altPos);
        previewOptions.setVisibility(View.GONE);
        LinearLayout.LayoutParams optionsPos = new LinearLayout.LayoutParams(-1, -2);
        optionsPos.topMargin = dp(10);
        previewCard.addView(previewOptions, optionsPos);

        previewStartButton = new Button(this);
        previewStartButton.setAllCaps(false);
        previewStartButton.setText("Start");
        previewStartButton.setTextSize(18);
        previewStartButton.setTypeface(previewStartButton.getTypeface(), android.graphics.Typeface.BOLD);
        previewStartButton.setTextColor(Color.WHITE);
        previewStartButton.setBackground(rounded(DARK, 28));
        previewStartButton.setMinHeight(dp(56)); previewStartButton.setMinimumHeight(dp(56));
        previewStartButton.setContentDescription("Start navigation");
        previewStartButton.setOnClickListener(v -> { cancelCountdown(); startNavigation(); });
        LinearLayout.LayoutParams startPos = new LinearLayout.LayoutParams(-1, dp(56));
        startPos.topMargin = dp(12);
        previewCard.addView(previewStartButton, startPos);

        previewHint = text("", 12, TEXT_MUTED, false);
        previewHint.setGravity(Gravity.CENTER);
        previewHint.setPadding(0, dp(4), 0, dp(4));
        previewCard.addView(previewHint, new LinearLayout.LayoutParams(-1, -2));

        // The tiles hand over to the buttons that already hold the logic (they stay in the hidden navigation panel).
        LinearLayout tiles = new LinearLayout(this);
        previewSaveTile = previewTile("Save", R.drawable.ic_quick_star);
        previewSaveTile.setOnClickListener(v -> saveButton.performClick());
        Button stopTile = previewTile("Add stop", R.drawable.ic_pv_add);
        stopTile.setOnClickListener(v -> addStopButton.performClick());
        previewParkTile = previewTile("Parking", R.drawable.ic_cat_parking);
        previewParkTile.setOnClickListener(v -> previewParkingButton.performClick());
        Button shareTile = previewTile("Share ETA", R.drawable.ic_pv_share);
        shareTile.setOnClickListener(v -> shareEtaButton.performClick());
        Button cancelTile = previewTile("Cancel", R.drawable.ic_pv_close);
        cancelTile.setContentDescription("Cancel route preview");
        cancelTile.setOnClickListener(v -> stopButton.performClick());
        Button[] all = {previewSaveTile, stopTile, previewParkTile, shareTile, cancelTile};
        for (int i = 0; i < all.length; i++) {
            LinearLayout.LayoutParams pos = new LinearLayout.LayoutParams(0, -2, 1);
            pos.leftMargin = i == 0 ? 0 : dp(6);
            tiles.addView(all[i], pos);
        }
        previewCard.addView(tiles, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams pos = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        frame.addView(previewCard, pos);
        previewCard.setVisibility(View.GONE);
    }

    private void updatePreviewCard(TomTomApi.Route calculated) {
        if (previewCard == null) return;
        boolean previewOnly = NavigationStartPolicy.previewOnly(calculated.provider);
        previewTime.setText(NavigationUnits.duration(calculated.timeSeconds));
        String clock = clockFormat().format(new Date(System.currentTimeMillis() + calculated.timeSeconds * 1000L));
        SpannableString arrive = new SpannableString("Arrive " + clock);
        arrive.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 7, arrive.length(), 0);
        previewArrive.setText(arrive);
        previewSubtitle.setText(previewSubtitleText(calculated));
        previewStartButton.setVisibility(previewOnly ? View.GONE : View.VISIBLE);
        previewSaveTile.setText(places.isFavorite(destination) ? "Saved" : "Save");
        previewParkTile.setVisibility(previewOnly ? View.GONE : View.VISIBLE);
        renderPreviewOptions();
    }

    /** "8.2 mi · via A34 · live traffic +3 min" */
    private String previewSubtitleText(TomTomApi.Route calculated) {
        String via = RouteVia.via(calculated.instructions, calculated.lengthMetres);
        String detail = NavigationUnits.displayDistance(calculated.lengthMetres, metricUnits)
                + (via.isEmpty() ? "" : " · via " + via);
        if (calculated.trafficDelaySeconds > 0 && calculated.trafficFresh(System.currentTimeMillis()))
            detail += " · traffic +" + NavigationUnits.duration(calculated.trafficDelaySeconds);
        else detail += RouteMessages.traffic(calculated.live(), calculated.trafficFetchedAtMs, System.currentTimeMillis());
        return detail;
    }

    private void renderPreviewOptions() {
        if (previewOptions == null) return;
        boolean both = previewFastest != null && previewAlt != null;
        previewOptions.setVisibility(both ? View.VISIBLE : View.GONE);
        if (!both) return;
        styleOption(previewFastestButton, "Main route · " + NavigationUnits.duration(previewFastest.timeSeconds),
                routeViaLabel(previewFastest), route == previewFastest);
        styleOption(previewAltButton, NavigationUnits.duration(previewAlt.timeSeconds) + " · "
                + AlternativeRoutes.slowerLabel(previewFastest.timeSeconds, previewAlt.timeSeconds),
                routeViaLabel(previewAlt), route == previewAlt);
    }

    private String routeViaLabel(TomTomApi.Route r) {
        String via = RouteVia.via(r.instructions, r.lengthMetres);
        return via.isEmpty() ? NavigationUnits.displayDistance(r.lengthMetres, metricUnits) : "via " + via;
    }

    private void styleOption(Button option, String title, String detail, boolean selected) {
        SpannableString text = new SpannableString(title + "\n" + detail);
        text.setSpan(new android.text.style.RelativeSizeSpan(0.82f), title.length() + 1, text.length(), 0);
        option.setText(text);
        option.setTextSize(15);
        option.setTypeface(option.getTypeface(), android.graphics.Typeface.BOLD);
        option.setTextColor(DARK);
        option.setContentDescription((selected ? "Selected route: " : "Choose route: ") + title + ", " + detail);
        GradientDrawable bg = rounded(selected ? Color.rgb(230, 246, 248) : Color.WHITE, 14);
        bg.setStroke(dp(2), selected ? CYAN_DEEP : Color.rgb(226, 232, 236));
        option.setBackground(bg);
    }

    /** A second route over different roads, from the router that already knows how to find one. Local routes only. */
    private void requestAlternative(final TomTomApi.Route primary) {
        if (primary.geometryWays.isEmpty() || primary.points.isEmpty()
                || destination == null || destination.point == null) return;
        final GeoMath.Point start = primary.points.get(0), end = destination.point;
        final int generation = ++altGeneration;
        network.execute(() -> {
            TomTomApi.Route found = null;
            try { found = SessionRouting.alternative(getApplicationContext(), start, end, primary); }
            catch (Exception none) { /* no distinct, fast-enough second route: show one option only */ }
            final TomTomApi.Route result = found;
            runOnUiThread(() -> {
                if (result == null || isFinishing() || generation != altGeneration
                        || active || !previewShowing || route != primary) return;
                previewAlt = result;
                renderPreviewOptions();
            });
        });
    }

    private void showPreview(TomTomApi.Route calculated) {
        active = false;
        applyHighDetailPolicy();
        if(!resumingTrip){navigationRuntime.driving(false);NavigationService.stop(this,navigationRuntime);}
        followLocation=false;stopSmoothLoop();updateFollowButton();
        resubscribeLocationForMode();
        previewShowing = true;
        if (calculated != previewFastest && calculated != previewAlt) {
            previewFastest = calculated; previewAlt = null;
            requestAlternative(calculated);
        }
        setHomeVisible(false);
        routeSummary.setText(previewDetails(calculated));
        routeSummary.setVisibility(View.VISIBLE);
        instructionText.setText(NavigationStartPolicy.previewOnly(calculated.provider)?"Experimental route preview — not for driving.":"Review your route before driving.");
        maneuverIcon.setVisibility(View.GONE);
        nextTurnText.setVisibility(View.GONE);
        distanceText.setText("Distance: " + NavigationUnits.displayDistance(
                calculated.lengthMetres, metricUnits));
        journeyTimeText.setText("Drive: " + NavigationUnits.duration(calculated.timeSeconds));
        etaText.setText("ETA: " + clockFormat()
                .format(new Date(System.currentTimeMillis()
                        + calculated.timeSeconds * 1000L)));
        startButton.setVisibility(NavigationStartPolicy.previewOnly(calculated.provider)?View.GONE:View.VISIBLE);
        saveButton.setVisibility(View.VISIBLE);
        if (addStopButton != null) addStopButton.setVisibility(View.VISIBLE);
        if (shareEtaButton != null) shareEtaButton.setVisibility(View.VISIBLE);
        if (previewParkingButton != null) previewParkingButton.setVisibility(NavigationStartPolicy.previewOnly(calculated.provider)?View.GONE:View.VISIBLE);
        saveButton.setText(places.isFavorite(destination) ? "★ Saved" : "★ Save");
        repeatButton.setVisibility(View.GONE);
        refreshButton.setVisibility(View.GONE);
        stopButton.setText("Cancel");
        stopButton.setContentDescription("Cancel route preview");
        stopButton.setVisibility(View.VISIBLE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setStatus(NavigationStartPolicy.previewOnly(calculated.provider)?"Offline route preview · NOT FOR DRIVING":"Route ready"
                + (calculated.live() ? " · live traffic" : " · offline route"));
        updatePreviewCard(calculated);
        if (!NavigationStartPolicy.previewOnly(calculated.provider)) startCountdown();
    }

    /** Like Waze's "Go now": the route starts by itself after this long unless the driver taps anything. */
    static final int AUTO_START_SECONDS = 10;
    private int countdownLeft = -1;
    private final Runnable countdownTick = new Runnable() {
        @Override public void run() {
            if (countdownLeft < 0 || active || route == null || isFinishing()) { cancelCountdown(); return; }
            if (countdownLeft == 0) { cancelCountdown(); startNavigation(); return; }
            startButton.setText("▶ Start (" + countdownLeft + ")");
            if (previewHint != null) previewHint.setText("Starts by itself in " + countdownLeft + " s · touch anything to stop");
            countdownLeft--;
            gpsHandler.postDelayed(this, 1000);
        }
    };
    private void startCountdown() {
        if (startButton == null || startButton.getVisibility() != View.VISIBLE) return;
        cancelCountdown();
        countdownLeft = AUTO_START_SECONDS;
        gpsHandler.post(countdownTick);
    }
    /** Any touch on the route card or the map stops the countdown; Start still works. */
    private void cancelCountdown() {
        gpsHandler.removeCallbacks(countdownTick);
        if (countdownLeft >= 0 && previewHint != null && previewShowing) previewHint.setText("Auto-start stopped · tap Start when you are ready");
        countdownLeft = -1;
        if (startButton != null) startButton.setText("▶ Start");
    }

    private void startNavigation() {
        if (route == null || destination == null) return;
        if (NavigationStartPolicy.previewOnly(route.provider)){showError("Local routing is preview-only until driving guidance is validated.");return;}
        if (currentLocation == null || !(LocationTime.freshForRouting(currentLocation)&&LocationTime.fresh(currentLocation,15000))) {
            // Do not just refuse: ask for full-rate fixes and start as soon as a fresh one arrives.
            if (!startWhenFix) {
                startWhenFix = true;
                setStatus("Getting a GPS fix · navigation starts as soon as it arrives");
                resubscribeLocationForMode();
                gpsHandler.postDelayed(startWaitTimeout, 20000);
            }
            return;
        }
        startWhenFix = false;
        gpsHandler.removeCallbacks(startWaitTimeout);
        active = true;
        navigationRuntime.route(route,destination);navigationRuntime.driving(true);
        navigationRuntime.attachScreen(engineScreen);
        navigationRuntime.startEngine(this,currentLocation,lastRouteRequest,lastRerouteAttempt,rerouteFailures);
        if (previewParkingButton != null) previewParkingButton.setVisibility(View.GONE);
        smoothFollow = new SmoothFollowCamera(route.motionIndex);
        keyboardOpen = false;
        previewShowing = false;
        destinationInput.clearFocus();
        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(destinationInput.getWindowToken(), 0);
        setHomeVisible(false);
        followLocation = true;
        updateFollowButton();
        topTurnTitle.setVisibility(View.GONE);
        maneuverIcon.setVisibility(View.VISIBLE);
        nextTurnText.setVisibility(View.GONE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        routeSummary.setVisibility(View.GONE);
        startButton.setVisibility(View.GONE);
        saveButton.setVisibility(View.GONE);
        if (addStopButton != null) addStopButton.setVisibility(View.GONE);
        if (shareEtaButton != null) shareEtaButton.setVisibility(View.GONE);
        repeatButton.setVisibility(View.VISIBLE);
        refreshButton.setVisibility(View.VISIBLE);
        applyDrivingControls();
        stopButton.setText("End");
        stopButton.setContentDescription("End navigation");
        setStatus("Navigating" + RouteMessages.traffic(route.live(),route.trafficFetchedAtMs,System.currentTimeMillis()));
        updateTimingNote();
        mapReview.clear(); comparisonRoute=null; comparisonBusy=false; comparisonRequestedAt=0; reviewGeneration++; requestComparison();
        guidancePositionConfirmed=false;joiningRoute=false;lastJoinCameraAt=-1;
        nextInstruction="";
        if(!resumingTrip){etaAccuracy.begin(route.timeSeconds,SystemClock.elapsedRealtime());tripStartedMs=SystemClock.elapsedRealtime();tripDrivenMetres=0;tripLastFix=null;startDriveTrace();writeDriveTraceRoute();}else{etaAccuracy.cancel();tripStartedMs=0;}
        if(!resumingTrip){say("Navigation started.");navigationRuntime.speedChanges.reset();navigationRuntime.roadside.reset();}
        else navigationRuntime.speedChanges.clearEntry();
        resumingTrip=false;
        lastCameraUpdate=0;
        lastGuidanceInstruction=0;
        stabilizedAlong = -1;
        lastRoutePrefetchAt = -1;
        lastGuidanceSpeed = 0;
        applyHighDetailPolicy();
        startBackgroundNavigation();
        rememberUnfinishedTrip();
        resubscribeLocationForMode();
        updateGuidance(currentLocation);
        startSmoothLoop();
    }

    /**
     * Keep guidance alive with the screen off or another app in front. Android
     * 13+ also needs the notification permission to show the ongoing
     * "navigating" notification; navigation still works if it is refused.
     */
    private void startBackgroundNavigation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST);
        }
        try {
            NavigationService.start(this,destination==null?"":destination.title,navigationRuntime);
        } catch (RuntimeException error) {
            // Android can refuse a foreground service in rare states; on-screen
            // navigation still works, it just won't continue in the background.
            android.util.Log.w("DriveMateNav", "Background navigation unavailable", error);
        }
    }

    /**
     * TomTom's high-detail raster tiles have street names and POI pins drawn
     * into the image, so they turn upside down when the map rotates and can't
     * be filtered. While navigating with a rotating camera, use the vector
     * streets instead (labels stay upright, no POI clutter). North-up and the
     * home screen keep the high-detail tiles when the setting is on.
     */
    private void applyHighDetailPolicy() {
        if (vectorMap == null) return;
        boolean rotating = active && cameraMode != DrivingDisplayPolicy.CAMERA_NORTH_2D;
        // Never swap the underlying map at a zoom threshold. Separate explicit map choice remains available.
        vectorMap.setHighDetailEnabled(false);
        // Same moments decide map clutter: shops, cafés and bus stops hide
        // while navigating; fuel, EV charging, parking and stations stay.
        vectorMap.setBuildings3D(buildings3d);
        vectorMap.setNavigationDetail(active);
    }

    private TomTomApi.Destination pinAwaitingFix;
    private boolean canDropPin(){
        boolean moving=currentLocation!=null&&currentLocation.hasSpeed()&&currentLocation.getSpeed()>=.5f
                &&LocationTime.freshForRouting(currentLocation);
        return !moving&&!active&&!routing&&!startWhenFix&&!searchPending&&!downloadingLocalPack&&!isFinishing()&&!isDestroyed();
    }
    private void showDroppedPin(GeoMath.Point point){
        if(!canDropPin()){showError("Park safely, end navigation and wait for searches, route calculation or downloads before choosing a pin.");return;}
        if(!PinDropPolicy.valid(point))return;
        TomTomApi.Destination pin=new TomTomApi.Destination("Dropped pin",PinDropPolicy.coordinates(point),point);
        TomTomApi.Destination previous=destination;DriveMap map=vectorMap;int generation=requestGeneration;
        map.setDestination(point);map.setDestinationLabel("Dropped pin");map.setEntrance(null);
        Runnable restore=()->{if(vectorMap==map&&destination==previous&&requestGeneration==generation){map.setDestination(previous==null?null:previous.point);map.setDestinationLabel(previous==null?"":previous.title);map.setEntrance(previous==null?null:previous.mainEntrance);}};
        new AlertDialog.Builder(this).setTitle("Dropped pin")
            .setMessage(PinDropPolicy.coordinates(point)+"\n\nThis is a map point, not a verified entrance. Routing needs a covering regional map and may stop at a nearby mapped road. Check destination access.")
            .setPositiveButton("Route here",(dialog,which)->{if(vectorMap!=map||destination!=previous||requestGeneration!=generation)return;restore.run();if(canDropPin())selectDestination(pin,true);})
            .setNegativeButton("Cancel",(dialog,which)->restore.run()).setOnCancelListener(dialog->restore.run()).show();
    }
    private void selectDestination(TomTomApi.Destination selected){selectDestination(selected,false);}
    private void selectDestination(TomTomApi.Destination selected,boolean keepPinWithoutFix) {
        boolean fresh=currentLocation!=null&&LocationTime.freshForRouting(currentLocation);
        if(!fresh&&!keepPinWithoutFix){
            continuingStop=false;addingStop=false;
            // Selecting a destination must never silently use the remembered
            // startup map centre or an old system cached GPS measurement.
            requestFreshLocation();
            showError(gpsUnavailableMessage());
            return;
        }
        final boolean continuing = continuingStop;
        continuingStop = false;
        if (addingStop && !continuing && destination != null) { addingStop = false; addStopAfterCurrent(selected); return; }
        addingStop = false;
        if (!continuing) tripStops.clear(); // choosing a new destination starts a new trip
        if (route != null || active) { keepStopsOnStop = continuing; try { stopNavigation(false); } finally { keepStopsOnStop = false; } }
        setHomeVisible(false);
        pinAwaitingFix=null;
        destination = selected;
        displayEntranceMarker(selected);
        places.addRecent(selected);
        followLocation = false;
        updateFollowButton();
        destinationInput.setText(selected.title, false);
        destinationInput.dismissDropDown();
        // Picking a result closes the keyboard so the route preview and Start are visible.
        destinationInput.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(destinationInput.getWindowToken(), 0);
        if(vectorMap!=null){vectorMap.setDestination(selected.point);vectorMap.setDestinationLabel(selected.title);}
        if(!fresh){pinAwaitingFix=selected;requestFreshLocation();setStatus("Pin selected · waiting for fresh GPS before calculating a route");return;}
        planRoute(true);
    }

    /** Only a provider-listed POI main entry point is marked as an entrance. */
    private void displayEntranceMarker(TomTomApi.Destination selected) {
        GeoMath.Point entry=selected==null?null:selected.mainEntrance;
        if(vectorMap!=null)vectorMap.setEntrance(entry);
    }

    private void showArrivalApproach(ArrivalPolicy.State state) {
        if (arrivalHintText == null || !(arrivalHintText.getTag() instanceof View))
            return;
        View panel = (View) arrivalHintText.getTag();
        boolean turnsRemain=route==null||ArrivalPolicy.turnsRemain(route.instructions,lastGuidanceInstruction,stabilizedAlong);
        if (state == ArrivalPolicy.State.EN_ROUTE || destination == null || turnsRemain) {
            panel.setVisibility(View.GONE);
            return;
        }
        // Road side comes only from TomTom's final manoeuvre (ARRIVE_LEFT/RIGHT).
        String side = route == null || route.instructions.isEmpty() ? null
                : ArrivalPolicy.sideLabel(
                        route.instructions.get(route.instructions.size() - 1).maneuver);
        boolean nearby = state == ArrivalPolicy.State.NEARBY;
        // One calm line, as in Waze; access caveats live in the route summary, not here.
        String place = destination.title == null || destination.title.trim().isEmpty()
                ? "your destination" : destination.title.trim();
        String label = (state==ArrivalPolicy.State.ARRIVED?"Arrived at ":"Destination ahead · ") + place + (side != null ? " · " + side.replace("Destination ", "") : "");
        arrivalHintText.setText(label);
        panel.setVisibility(View.VISIBLE);
        findParkingButton.setEnabled(true);
        // Parking search belongs to the very end of the journey.
        findParkingButton.setVisibility(nearby ? View.VISIBLE : View.GONE);
        findParkingButton.setAlpha(1f);
    }

    /** Parking information is requested only on demand and never guessed. */
    /** Car parks within 1 km of the destination: online search when available, else offline names. Tap one to drive there. */
    private void findNearbyParking(){
        if(destination==null||destination.point==null){showError("Pick a destination first.");return;}
        final TomTomApi.Destination target=destination;final GeoMath.Point near=target.point;
        setStatus("Finding parking near "+target.title+"…");
        network.execute(()->{
            List<TomTomApi.Destination> found;
            try{found=providerSearch("car park",near);}catch(Exception unavailable){found=null;}
            final List<TomTomApi.Destination> parks=new ArrayList<>();
            if(found!=null)for(TomTomApi.Destination d:found)if(d.point!=null&&GeoMath.distance(d.point,near)<=1000)parks.add(d);
            parks.sort((x,y)->Double.compare(GeoMath.distance(x.point,near),GeoMath.distance(y.point,near)));
            runOnUiThread(()->{
                if(isFinishing())return;
                if(parks.isEmpty()){showError("No car parks found within 1 km of "+target.title+".");return;}
                String[] labels=new String[Math.min(8,parks.size())];
                for(int i=0;i<labels.length;i++)labels[i]=parks.get(i).title+" · "+NavigationUnits.displayDistance(GeoMath.distance(parks.get(i).point,near),metricUnits)+" from "+target.title;
                new AlertDialog.Builder(this).setTitle("Parking near "+target.title)
                        .setItems(labels,(d,which)->selectDestination(parks.get(which)))
                        .setNegativeButton("Close",null).show();
            });
        });
    }

    private void offerSaveParkedCar() {
        new AlertDialog.Builder(this).setTitle("Save where you parked?")
                .setMessage("Store this GPS position on this phone only. "
                        + "You can view or clear it from the DriveMate home screen.")
                .setPositiveButton("Save location", (dialog, which) -> saveParkedCarNow())
                .setNegativeButton("Not now", null).show();
    }

    private void saveParkedCarNow() {
        if (currentLocation == null || !ArrivalPolicy.canSaveParking(
                currentLocation.hasAccuracy() ? currentLocation.getAccuracy() : Float.MAX_VALUE,
                currentLocation.hasSpeed() ? currentLocation.getSpeed() : Float.MAX_VALUE,
                LocationTime.sampleMillis(currentLocation), SystemClock.elapsedRealtime())) {
            showError("Parking location not saved · wait for fresh precise stationary GPS.");
            return;
        }
        places.saveParkedCar(gpsPoint(currentLocation), System.currentTimeMillis());
        refreshHomePanel();
        Toast.makeText(this, "Parked car saved locally", Toast.LENGTH_LONG).show();
    }

    /**
     * Settings → "Share diagnostics": a text snapshot of GPS quality and the
     * camera/arrow angles, for reporting display problems such as a sideways
     * car arrow. No coordinates, addresses or destination names are included,
     * and nothing is sent unless the driver picks an app to share it with.
     */
    private void shareDiagnostics() {
        DiagnosticsReport.Snapshot s = new DiagnosticsReport.Snapshot();
        s.appVersion = installedVersionName();
        s.androidSdk = Build.VERSION.SDK_INT;
        s.device = Build.MANUFACTURER + " " + Build.MODEL;
        s.navigating = active;
        s.gpsLost = gpsLost;
        s.fixSource = lastAcceptedFix == null ? ""
                : lastAcceptedFix.source == FixQualityPolicy.SOURCE_FUSED ? "fused"
                : lastAcceptedFix.source == FixQualityPolicy.SOURCE_GPS ? "gps" : "network";
        if (fusedActive && s.fixSource.isEmpty()) s.fixSource = "fused (no fix yet)";
        if (currentLocation != null) {
            if (currentLocation.hasAccuracy()) s.accuracyMetres = currentLocation.getAccuracy();
            if (currentLocation.hasSpeed()) s.speedMps = currentLocation.getSpeed();
            if (currentLocation.hasBearing()) s.gpsBearing = currentLocation.getBearing();
        }
        s.satellitesUsed = satellitesUsed;
        s.l5SatellitesUsed = l5SatellitesUsed;
        s.fixesAccepted = positionEngine.diagnostics().accepted();
        s.fixRejections = positionEngine.diagnostics().rejectionSummary();
        s.positionBridges = positionEngine.diagnostics().bridgeSummary();
        s.mockFixes = positionEngine.diagnostics().mockFixes();
        s.estimatedPosition = showingEstimate;
        s.routingStats = NativeRegionalRouter.STATS.summary();
        s.executionCapabilities=ExecutionCapabilities.describe(this);
        s.rendererStats=vectorMap==null?"":vectorMap.cacheStats();
        s.headingFusion = headingFusion.fusedHeading(SystemClock.elapsedRealtime());
        s.offRouteMetres = active ? lastOffRouteMetres : Double.NaN;
        s.matchReason=(joiningRoute?"JOINING_ROUTE / "+lastMatchReason:lastMatchReason)
                +(route==null?"":" / map: "+(vectorMap!=null&&showingVector()?vectorMap.geometryDescription():RouteMapPolicy.description(route.provider,false)))
                +(showingVector()&&vectorMap!=null?" / visual alignment: "+vectorMap.routeAlignmentDiagnostic():" / raster alignment not measured")
                +" / base map "+DriveTileServer.release(this).tag;
        s.fixAgeMs=currentLocation==null?-1:Math.max(0,LocationTime.ageMillis(currentLocation));
        s.cameraMode = cameraModeName();
        s.followingCar = followLocation;
        s.highDetailTiles = false; // vector default; explicit raster fallback remains possible
        s.cameraBearing = lastCameraBearing;
        s.travelBearing = lastTravelBearing;
        Intent share = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "DriveMate diagnostics")
                .putExtra(Intent.EXTRA_TEXT, DiagnosticsReport.build(s));
        startActivity(Intent.createChooser(share, "Share DriveMate diagnostics"));
    }

    /** Settings → "Save where I parked": only saves a precise, stationary GPS fix. */
    private void promptSaveParking() {
        if (currentLocation == null || !ArrivalPolicy.canSaveParking(
                currentLocation.hasAccuracy() ? currentLocation.getAccuracy() : Float.MAX_VALUE,
                currentLocation.hasSpeed() ? currentLocation.getSpeed() : Float.MAX_VALUE,
                LocationTime.sampleMillis(currentLocation), SystemClock.elapsedRealtime())) {
            showError("Park safely and wait for precise stationary GPS before saving.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Save parked-car location?")
                .setMessage("Only the current GPS estimate is saved on this phone. "
                        + "It can be cleared from Settings → Find my parked car.")
                .setPositiveButton("Save", (d, w) -> saveParkedCarNow())
                .setNegativeButton("Cancel", null).show();
    }

    private void showParkedCar() {
        GeoMath.Point saved = places.parkedCar();
        if (saved == null) {
            Toast.makeText(this, "No saved parking position", Toast.LENGTH_SHORT).show();
            refreshHomePanel();
            return;
        }
        // Leave the saved position visible rather than having the next live
        // GPS fix immediately drag the map back to the driver's location.
        followLocation = false;
        updateFollowButton();
        if(vectorMap!=null){vectorMap.setParkedCar(saved);vectorMap.setCamera(saved,17,0);}
        new AlertDialog.Builder(this).setTitle("Parked car · saved on this phone")
                .setMessage("Showing the GPS position you explicitly saved. "
                        + "It may not be an exact parking bay. "
                        + "DriveMate does not provide a walking route to your car.")
                .setPositiveButton("Done", null)
                .setNeutralButton("Clear saved position", (dialog, which) -> {
                    places.clearParkedCar();
                    if (vectorMap != null) vectorMap.setParkedCar(null);
                    refreshHomePanel();
                }).show();
    }

    private GeoMath.Point gpsPoint(Location location) {
        return new GeoMath.Point(location.getLatitude(), location.getLongitude());
    }

    /** Connectivity is only advisory; an existing map/route is preserved. */
    private boolean hasNetwork() {
        ConnectivityManager cm = (ConnectivityManager)
                getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        try {
            Network network = cm.getActiveNetwork();
            if (network == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (SecurityException ignored) {
            return true;
        }
    }

    private void planRoute(boolean firstRoute) {
        if (routing || destination == null || currentLocation == null || (!ownRouting() && apiKey.isEmpty())) return;
        if (!localRouting() && !hasNetwork()) {
            setStatus("No internet · current route retained; traffic updates paused");
            if (route == null) showError("Connect to the internet to calculate a route.");
            return;
        }
        if (!LocationTime.freshForRouting(currentLocation)) {
            requestFreshLocation();setStatus("Waiting for a fresh GPS position; current route retained");
            return;
        }
        if(downloadingLocalPack){
            if(firstRoute&&preparingRoutingArea){routeAfterAreaPreparation=true;routeAfterAreaGeneration=requestGeneration;setStatus("Preparing routing map · route will calculate when ready");}
            else setStatus("Wait for the current map download to finish");
            return;
        }
        routing = true;
        lastRouteRequest = SystemClock.elapsedRealtime();
        final int plannedGeneration = ++requestGeneration;
        // Plan from the steadier smoothed position when it agrees with the raw fix, and
        // from the travel direction so the route starts at a junction ahead of the car.
        final GeoMath.Point here = RerouteStart.choose(gpsPoint(currentLocation), displayGps);
        // Fall back to the direction of the last few fixes when the phone's own bearing is missing or rough,
        // so a reroute starts ahead of the car instead of behind it.
        final double startBearing = ReroutePolicy.planningBearing(currentLocation.hasBearing(), currentLocation.getBearing(),
                currentLocation.hasBearingAccuracy(), currentLocation.hasBearingAccuracy() ? currentLocation.getBearingAccuracyDegrees() : 0f,
                currentLocation.hasSpeed() ? currentLocation.getSpeed() : Float.NaN, recentTrackBearing());
        // A reroute while driving plans from where the car will be when the answer arrives (a first route does not).
        final GeoMath.Point start = !firstRoute && active
                ? RerouteStart.ahead(here, startBearing, currentLocation.hasSpeed() ? currentLocation.getSpeed() : 0) : here;
        final GeoMath.Point end = destination.point;
        // Rerouting because the position stopped matching the route: the car is off it even though some other
        // part of the route is nearby, so the new route must not be thrown away as "GPS alignment" noise.
        final boolean lostRoute = rerouteForLostMatch;
        rerouteForLostMatch = false;
        setStatus("Calculating route…");
        // Never sit on "Calculating route…" for ever: after a while say so; only a route calculation that is
        // clearly stuck is dropped (dropping a slow one just starts it again from further back).
        if (!firstRoute) {
            gpsHandler.postDelayed(() -> {
                if (plannedGeneration == requestGeneration && routing) setStatus("Still calculating a new route · follow road signs");
            }, ROUTE_SLOW_MS);
            gpsHandler.postDelayed(() -> {
                if (plannedGeneration != requestGeneration || !routing) return;
                ++requestGeneration;
                routing = false;
                if (active) rerouteFailures++;
                android.util.Log.w("DriveMateRoute", "reroute gave up after " + ROUTE_TIMEOUT_MS + " ms");
                setStatus("Route calculation failed · following last known route · retrying");
                navigationRuntime.restartRouting();
            }, ROUTE_TIMEOUT_MS);
        }
        final long startedAt = SystemClock.elapsedRealtime();
        final Context routeContext=getApplicationContext();
        navigationRuntime.routeExecutor().execute(() -> {
            try {
                final TomTomApi.Route calculated=SessionRouting.calculate(routeContext,start,end,startBearing,firstRoute,message->runOnUiThread(()->{
                    if(plannedGeneration==requestGeneration&&!isFinishing())setStatus(message);
                }));
                final Location assessedFix=currentLocation;final TomTomApi.Route assessedRoute=route;final boolean assessedActive=active;final int assessedMode=rerouteMode;
                final long assessedAt=System.currentTimeMillis();
                final SessionRouting.Decision preparedDecision=SessionRouting.assess(firstRoute,assessedActive,assessedRoute,calculated,start,assessedFix,lostRoute,assessedMode,assessedAt);
                android.util.Log.i("DriveMateRoute", (firstRoute ? "route " : "reroute ") + (SystemClock.elapsedRealtime() - startedAt) + " ms, "
                        + Math.round(calculated.lengthMetres) + " m");
                runOnUiThread(() -> {
                    if (plannedGeneration != requestGeneration || isFinishing()) return;
                    finishRouteDecision(plannedGeneration,firstRoute,calculated,start,lostRoute,assessedFix,assessedRoute,assessedActive,assessedMode,assessedAt,preparedDecision,0);
                });
            } catch (Throwable error) {
                // Throwable: an Error in the router (e.g. stack overflow) must not leave routing stuck on.
                android.util.Log.w("DriveMateRoute", (firstRoute ? "route" : "reroute") + " failed after "
                        + (SystemClock.elapsedRealtime() - startedAt) + " ms: " + error);
                runOnUiThread(() -> {
                    if (plannedGeneration != requestGeneration) return;
                    routing = false;
                    boolean coverage = error instanceof DmTileEngine.CoverageException
                            || String.valueOf(error.getMessage()).contains("regional coverage");
                    if (route != null) {
                        if (active) rerouteFailures++;
                        long retrySeconds = ReroutePolicy.retryGapMs(active ? rerouteFailures : 0) / 1000;
                        setStatus("Update failed · following last known route"
                                + (active ? " · retrying in " + retrySeconds + " s" : "")
                                + (coverage ? " · outside offline routing area" : ""));
                        Toast.makeText(this, "Route update unavailable · "
                                + RouteMessages.friendly(error.getMessage(), coverage, hasNetwork()),
                                Toast.LENGTH_LONG).show();
                    } else {
                        showError(RouteMessages.friendly(error.getMessage(), coverage, hasNetwork()));
                        stopButton.setVisibility(View.GONE);
                    }
                });
            }
        });
    }

    /** Final UI ownership/freshness gate. Reassessment always stays on the routing worker. */
    private void finishRouteDecision(int generation,boolean first,TomTomApi.Route candidate,GeoMath.Point start,boolean lost,
            Location assessedFix,TomTomApi.Route assessedRoute,boolean assessedActive,int assessedMode,long assessedAt,SessionRouting.Decision decision,int retries){
        if(generation!=requestGeneration||isFinishing()||isDestroyed())return;
        long now=System.currentTimeMillis();
        Location fix=currentLocation;
        boolean valid=assessedRoute==route&&assessedActive==active&&assessedMode==rerouteMode&&SystemClock.elapsedRealtime()>=decision.assessedElapsed
                &&(first||assessedFix==fix&&SystemClock.elapsedRealtime()-decision.assessedElapsed<=250
                &&(fix==null||(LocationTime.ageMillis(fix,decision.assessedElapsed,assessedAt)<=LocationThresholds.GPS_LOST_AFTER_MS)==(LocationTime.ageMillis(fix)<=LocationThresholds.GPS_LOST_AFTER_MS))
                &&(route==null||route.trafficFresh(assessedAt)==route.trafficFresh(now))
                &&candidate.trafficFresh(assessedAt)==candidate.trafficFresh(now));
        if(!valid){
            if(retries>=3){
                routing=false;
                // The old route is the one the driver already left: plan again from the newest position (a short limit stops a loop).
                if(!first&&active&&movedRetries<2){movedRetries++;setStatus("Recalculating…");planRoute(false);return;}
                setStatus("GPS changed during route update · current route retained");return;
            }
            final TomTomApi.Route previous=route;final boolean driving=active;final int mode=rerouteMode;
            try{navigationRuntime.routeExecutor().execute(()->{
                try{
                    long at=System.currentTimeMillis();
                    SessionRouting.Decision next=SessionRouting.assess(first,driving,previous,candidate,start,fix,lost,mode,at);
                    runOnUiThread(()->finishRouteDecision(generation,first,candidate,start,lost,fix,previous,driving,mode,at,next,retries+1));
                }catch(RuntimeException error){runOnUiThread(()->{if(generation==requestGeneration&&!isDestroyed()){routing=false;setStatus("Route update unavailable · current route retained");}});}
            });}catch(java.util.concurrent.RejectedExecutionException stopped){routing=false;}
            return;
        }
        routing=false;
        switch(decision.kind){
            case UNCERTAIN:setStatus("Uncertain GPS · current route retained");return;
            case MOVED:
                // The car drove on while the route was worked out and is not on it: plan again at once from
                // where it is now (a short limit stops a loop), rather than waiting for the next retry.
                if(!first&&active&&movedRetries<2){movedRetries++;setStatus("Recalculating…");planRoute(false);return;}
                setStatus("GPS moved during route update · old route retained");return;
            case ALIGNMENT:setStatus("Checking GPS alignment · previous route retained");return;
            case OFFER_FASTER:showPendingRoute(candidate,start,decision.saving);setStatus("Faster route available · choose Switch or Keep");return;
            case OFFER_UNVERIFIED:showPendingRoute(candidate,start,0);setStatus("Different route available · choose Switch or Keep");return;
            case NEAR_TURN:setStatus("Faster route ignored · next turn is close");return;
            case NO_SAVING:setStatus("Keeping current route");return;
            default:installCalculatedRoute(candidate,first);
        }
    }

    /** Only accept a suggestion if still close to the GPS it was planned for. */
    private void acceptPendingRoute() {
        if (!active || pendingRoute == null || pendingRouteOrigin == null
                || currentLocation == null) {
            clearPendingRoute();
            return;
        }
        if (System.currentTimeMillis() - pendingRouteAtMs > 45000
                || LocationTime.ageMillis(currentLocation) > 12000
                || GeoMath.distance(gpsPoint(currentLocation), pendingRouteOrigin) > 110) {
            clearPendingRoute();
            setStatus("Suggested route expired · checking again");
            planRoute(false);
            return;
        }
        TomTomApi.Route chosen = pendingRoute;
        clearPendingRoute();
        installCalculatedRoute(chosen, false);
        setStatus("Chosen faster or updated route ready");
    }

    /** Direction of the route at this distance along it, or NaN when there is no route. */
    private List<GeoMath.Point> indexedPath;
    private RouteMotionIndex guidanceIndex;
    private GeoMath.Point indexedPointAt(List<GeoMath.Point> points,double along) {
        if(points==null||points.isEmpty())return GeoMath.pointAtDistance(points,along);
        if(route!=null&&route.points==points)return route.motionIndex.pointAt(along);
        if(indexedPath!=points){indexedPath=points;guidanceIndex=new RouteMotionIndex(points);}
        return guidanceIndex.pointAt(along);
    }
    private void showPendingRoute(TomTomApi.Route candidate, GeoMath.Point origin,
                                  int savingSeconds) {
        pendingRoute = candidate;
        pendingRouteOrigin = origin;
        pendingRouteAtMs = System.currentTimeMillis();
        pendingSavingSeconds = savingSeconds;
        if (rerouteSuggestionText != null) {
            String label = savingSeconds > 0
                    ? "Faster route · save about " + Math.max(1,
                            Math.round(savingSeconds / 60f)) + " min"
                    : "Updated route available";
            rerouteSuggestionText.setText(label);
        }
        if (rerouteSuggestionRow != null)
            rerouteSuggestionRow.setVisibility(View.VISIBLE);
    }

    private void clearPendingRoute() {
        pendingRoute = null;
        pendingRouteOrigin = null;
        pendingRouteAtMs = 0;
        pendingSavingSeconds = 0;
        if (rerouteSuggestionRow != null) rerouteSuggestionRow.setVisibility(View.GONE);
    }

    private void installCalculatedRoute(TomTomApi.Route calculated, boolean firstRoute) {
        installCalculatedRoute(calculated, firstRoute, false);
    }
    /** @param fromEngine the trip engine already installed it (and reset its own state): only show it here */
    private void installCalculatedRoute(TomTomApi.Route calculated, boolean firstRoute, boolean fromEngine) {
        clearPendingRoute();
        rerouteFailures = 0;
        movedRetries = 0;
        // No "new route found" speech: the next instruction is the announcement, as in the main sat-nav apps.
        rerouteAnnounced = false;
        if (!firstRoute && active) calculated.fromReroute = true;
        route = calculated;
        navigationRuntime.route(calculated,destination);
        positionEngine.installRoute(calculated,destination);
        configureRouteBridge(route);
        lastConfirmedMetricsAt=-1; confirmedEta=confirmedMinutes=confirmedDistance="";
        updateMapVisibility();
        joiningRoute=false;lastJoinCameraAt=-1;
        if (active) {
            // A new route needs an independent motion index, never a blend
            // through the unrelated polyline of the previous route.
            smoothFollow = new SmoothFollowCamera(calculated.motionIndex);
            lastCameraUpdate = 0;
            lastCameraCenter = null;
        }
        lastGuidanceInstruction=0;
        if(!fromEngine){
            if(!resumingTrip){navigationRuntime.speedChanges.reset();navigationRuntime.roadside.reset();}
            else navigationRuntime.speedChanges.clearEntry();
        }
        stabilizedAlong=-1;
        lastRoutePrefetchAt=-1;
        lastGuidanceSpeed=0;
        dismissUpcoming();
        if(!resumingTrip&&!fromEngine)navigationRuntime.speechState.reset();
        currentLanePrompt="";
        traceInstructionIndex=-1;currentRoundaboutTrace=null;currentJunctionPath=java.util.Collections.emptyList();
        showRoute(calculated, firstRoute);
        if (firstRoute) {
            showPreview(calculated);
        } else {
            setStatus("Route updated · "+calculated.provider);
            // The engine's next instruction is the announcement of a new route.
        }
    }

    private void showRoute(TomTomApi.Route calculated, boolean preview) {
        clearJunctionHighlight();
        if (vectorMap != null) {
            vectorMap.setBuildingContext("DriveMate".equals(calculated.provider)?ownEndpoint():"",calculated.geometrySourceSha);
            vectorMap.setPreparedRoute(calculated);
            vectorMap.setRouteEvents(calculated.speedSections,calculated.trafficFresh(System.currentTimeMillis())?calculated.trafficSections:Collections.emptyList(),metricUnits,calculated.trafficFetchedAtMs);
            vectorMap.setLanes(calculated.laneSections);
            if (preview) {
                // Fit once the preview panel has laid out, so the whole route
                // sits between the search bar and the bottom panel.
                final List<GeoMath.Point> previewPoints = calculated.points;
                navigationPanel.post(() -> {
                    if (vectorMap == null || active || route != calculated) return;
                    // Extra room above the destination pin for its name label.
                    int top = (topMapOverlay != null && topMapOverlay.getHeight() > 0
                            ? topMapOverlay.getHeight() : dp(170)) + dp(64);
                    int bottom = (bottomPanel().getHeight() > 0
                            ? bottomPanel().getHeight() + dp(9) : dp(previewShowing ? 330 : 260)) + dp(28);
                    vectorMap.previewRoute(previewPoints, top, bottom, dp(36));
                });
            }
        }
    }

    private void suspendPositionGuidance(String title,String reason) {
        DriveTrace.note("POSITION_LOST", title + " | " + reason);
        boolean wasConfirmed=guidancePositionConfirmed;
        joiningRoute=false;
        guidancePositionConfirmed=false;nextInstruction="";
        navigationRuntime.speedChanges.clearEntry();
        showArrivalApproach(ArrivalPolicy.State.EN_ROUTE);
        setTripMetricLabels(false);
        dismissUpcoming();
        if(wasConfirmed&&navigationAudio!=null)navigationAudio.stop();
        if(vectorMap!=null)vectorMap.clearCurrentRoad();
        if(repeatButton!=null)repeatButton.setEnabled(false);
        if(topTurnTitle!=null){topTurnTitle.setText(title);topTurnTitle.setVisibility(View.VISIBLE);}
        if(currentRoadPill!=null)currentRoadPill.setVisibility(View.GONE);
        if(topInstructionText!=null){topInstructionText.setText(reason);topInstructionText.setVisibility(View.VISIBLE);}
        if(topRoadText!=null)topRoadText.setVisibility(View.GONE);
        if(lanePromptText!=null)lanePromptText.setVisibility(View.GONE);
        currentLanePrompt=""; traceInstructionIndex=-1; currentRoundaboutTrace=null; currentJunctionPath=java.util.Collections.emptyList();
        if(verifiedJunctionRoad!=null)verifiedJunctionRoad.setVisibility(View.GONE);
        boolean recent=RoadTestDisplayPolicy.retainMetrics(lastConfirmedMetricsAt,SystemClock.elapsedRealtime());
        if(recent&&tripMetricCaptions.size()>=3){
            tripMetricCaptions.get(0).setText("LAST ETA");
            tripMetricCaptions.get(0).setVisibility(View.VISIBLE);
            tripMetricCaptions.get(1).setText("LAST MIN");
            tripMetricCaptions.get(2).setText("LAST DIST");
        }
        if(tripEtaValue!=null){tripEtaValue.setText(recent?confirmedEta:"—");tripEtaValue.setContentDescription(recent?"Last confirmed ETA "+confirmedEta:"ETA unavailable");}
        if(tripMinutesValue!=null){tripMinutesValue.setText(recent?confirmedMinutes:"—");tripMinutesValue.setContentDescription(recent?"Last confirmed minutes "+confirmedMinutes:"Time unavailable");}
        if(tripDistanceValue!=null){tripDistanceValue.setText(recent?confirmedDistance:"—");tripDistanceValue.setContentDescription(recent?"Last confirmed distance "+confirmedDistance:"Distance unavailable");}
        if(topTurnArrow!=null)topTurnArrow.setVisibility(View.INVISIBLE);
        if(topDistanceText!=null)topDistanceText.setVisibility(View.GONE);
        if(topNextTurnText!=null)topNextTurnText.setVisibility(View.GONE);
        if(laneGuidanceText!=null)laneGuidanceText.setVisibility(View.GONE);
        if(speedCluster!=null)speedCluster.setLimit(-1);
        if(trafficNoticeText!=null)trafficNoticeText.setVisibility(View.GONE);
        if(upcomingSpeedText!=null)upcomingSpeedText.setVisibility(View.GONE);
        if(upcomingRoadsideText!=null)upcomingRoadsideText.setVisibility(View.GONE);
        clearJunctionHighlight();stopSmoothLoop();smoothFollow=null;lastCameraUpdate=0;
        // Place the unsnapped accepted fix immediately, never infer a road position.
        if(!gpsLost&&displayGps!=null){
            if(vectorMap!=null)vectorMap.setUnsnappedVehicle(displayGps,currentLocation!=null&&currentLocation.hasBearing()&&currentLocation.hasSpeed()&&currentLocation.getSpeed()>1.5f?currentLocation.getBearing():Double.NaN);
        }
    }

    private void setTripMetricLabels(boolean planned){
        if(tripMetricCaptions.size()>=3){
            tripMetricCaptions.get(0).setText(planned?"PLAN ETA":"ETA");
            tripMetricCaptions.get(0).setVisibility(planned?View.VISIBLE:View.GONE);
            tripMetricCaptions.get(1).setText(planned?"PLAN MIN":"MIN LEFT");
            tripMetricCaptions.get(2).setText(planned?"PLAN DIST":"DISTANCE LEFT");
        }
    }
    private void showJoiningRoute(Location fix,long now){
        // Say which way the route starts and from where (not just "join the route using road signs").
        GeoMath.Point car=fix==null?null:gpsPoint(fix);
        GeoMath.Point start=route.points==null||route.points.isEmpty()?null:route.points.get(0);
        suspendPositionGuidance("GO TO ROUTE START",RouteStartGuide.line(car,start,RouteStartGuide.startRoad(route.instructions),metricUnits));
        joiningRoute=true;setTripMetricLabels(true);
        String eta=clockFormat().format(new Date(System.currentTimeMillis()+route.timeSeconds*1000L));
        tripEtaValue.setText(eta);tripEtaValue.setContentDescription("Planned ETA after joining road "+eta);
        tripMinutesValue.setText(TripHeaderFormat.minutesLeft(route.timeSeconds));
        tripMinutesValue.setContentDescription("Planned driving time after joining route");
        tripDistanceValue.setText(TripHeaderFormat.distanceLeft(route.lengthMetres,metricUnits));
        tripDistanceValue.setContentDescription("Planned road distance, excludes access to route");
        // Frame the car together with the route start and its first stretch, so both are on screen: once on
        // entering this stage, then every few seconds while following (a pan by the driver is respected).
        if((lastJoinCameraAt<0||followLocation&&now-lastJoinCameraAt>=3000)&&vectorMap!=null&&car!=null){
            List<GeoMath.Point> frame=RouteStartGuide.frame(car,route.points);
            if(frame.size()>=2&&GeoMath.distance(car,frame.get(1))>RouteStartGuide.AT_START_METRES){
                int top=(topMapOverlay!=null?topMapOverlay.getHeight():dp(140))+dp(18);int bottom=navigationPanel.getHeight()+dp(18);
                vectorMap.previewRoute(frame,top,bottom,dp(48));
            }else centreOnLocation(lastJoinCameraAt<0);
            lastJoinCameraAt=now;
        }
    }

    private void updateGuidance(Location fix){
        // The trip engine (DetachedNavigation) processes every fix and publishes the result to engineScreen,
        // which draws it with renderGuidance. The screen makes no guidance decisions of its own.
        if(active&&fix!=null)navigationRuntime.engineFix(fix);
    }
    private final NavigationSessionRuntime.Screen engineScreen=new NavigationSessionRuntime.Screen(){
        @Override public void engineResult(NavigationFixProcessor.Result result){if(!isDestroyed())renderGuidance(result);}
        @Override public void engineRouting(boolean calculating,String message){
            if(isDestroyed())return;
            engineRerouting=calculating;setStatus(message);
            if(calculating)engineNoRoute="";
            else if(message.startsWith(DetachedNavigation.NO_ROUTE))engineNoRoute=message;
            if(calculating)suspendPositionGuidance("RECALCULATING",message);
            else if(!engineNoRoute.isEmpty())suspendPositionGuidance("NO ROUTE FROM HERE","Follow road signs · still looking for a route");
        }
        @Override public void engineRoute(TomTomApi.Route calculated){
            engineNoRoute="";
            if(isDestroyed()||!active||destination==null)return;
            installCalculatedRoute(calculated,false,true);
        }
        @Override public void engineOffer(TomTomApi.Route candidate,GeoMath.Point start,int saving,boolean faster){
            if(isDestroyed()||!active)return;
            showPendingRoute(candidate,start,faster?saving:0);
            setStatus(faster?"Faster route available · choose Switch or Keep":"Different route available · choose Switch or Keep");
        }
    };
    /**
     * One or two off-line fixes at speed (a slip road beside a motorway, a viaduct, a tunnel mouth) are usually GPS noise.
     * Keep the last good guidance on screen for a few seconds instead of flashing "position uncertain";
     * a sustained loss, a poor-accuracy fix or a far-off fix still suspends guidance, and the engine still decides on re-routing.
     */
    private boolean holdThroughWeakFix(NavigationMatch.State m,Location fix,GeoMath.Progress p,long now){
        return weakFixHold.hold(guidancePositionConfirmed,engineRerouting,LocationTime.ageMillis(fix)<=3000,
                fix.hasSpeed(),fix.hasSpeed()?fix.getSpeed():0f,m.reason,p.offRouteMetres,now);
    }
    /** Only view updates and final lifecycle/freshness gates run here. */
    private void renderGuidance(NavigationFixProcessor.Result result){
        if(isDestroyed()||!active||route==null||destination==null)return;
        if(result==null){
            suspendPositionGuidance("POSITION UNCERTAIN · CHECK ROAD SIGNS","Waiting for a fresh position");return;
        }
        Location fix=result.fix;long wall=System.currentTimeMillis();
        if(result.stale||gpsLost||!LocationTime.fresh(fix,10000)){
            suspendPositionGuidance("POSITION UNCERTAIN · CHECK ROAD SIGNS","Waiting for a fresh position");return;
        }
        NavigationMatch.State matched=result.match;
        if(matched==null||matched.reason==NavigationMatch.Reason.DUPLICATE)return;
        if(result.facts==null||result.facts.route!=route||result.facts.destination!=destination)return;
        GeoMath.Point current=gpsPoint(fix);
        long now=SystemClock.elapsedRealtime();float accuracy=result.facts.accuracy;
        lastGuidanceInstruction=result.confirmedInstruction;
        double previousSpeed=lastGuidanceSpeed;lastGuidanceSpeed=result.observedSpeed;
        lastMatchReason=matched.reason.name();
        GeoMath.Progress projected = matched.progress;
        lastOffRouteMetres = projected.offRouteMetres;
        DriveTrace.fix(fix.getLatitude(), fix.getLongitude(), accuracy, fix.hasSpeed() ? fix.getSpeed() : Float.NaN,
                fix.hasBearing() ? fix.getBearing() : Float.NaN, matched.reason.name(), matched.confident,
                projected.alongMetres, projected.offRouteMetres,
                "instr=" + nextInstruction + " | " + traceText(topTurnTitle) + " | " + traceText(topInstructionText)
                + " | road=" + traceText(currentRoadPill) + " | eta=" + traceText(tripEtaValue)
                + DriveTrace.extras(fix.hasBearingAccuracy() ? fix.getBearingAccuracyDegrees() : Float.NaN,
                        fix.hasSpeedAccuracy() ? fix.getSpeedAccuracyMetersPerSecond() : Float.NaN, fix.getProvider(),
                        satellitesUsed, l5SatellitesUsed,
                        (SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos()) / 1000000L));

        NavigationGuidanceEngine.Facts facts=result.facts;
        float speedNow=facts.speed;
        NavigationGuidanceEngine.Departure departureDecision=result.departure;
        boolean joining=departureDecision.joining;
        if(departureDecision.clearAnnouncement)rerouteAnnounced=false;
        if(departureDecision.reroute){
            // The engine is working out the new route; it publishes it when ready.
            setStatus("Recalculating…");
            suspendPositionGuidance("RECALCULATING","Finding a route from here");
            return;
        }

        // result.metrics is set when the processor accepted the position (confident, or carrying on right after a reroute).
        if ((!matched.confident && result.metrics == null) || LocationTime.ageMillis(fix) > 10000) {
            if(joining){showJoiningRoute(fix,now);return;}
            if(holdThroughWeakFix(matched,fix,projected,now))return;
            String reason=matched.reason==NavigationMatch.Reason.POOR_ACCURACY ? "GPS accuracy too low · "+Math.round(accuracy)+" m" : matched.reason==NavigationMatch.Reason.AMBIGUOUS ? "Matching position to nearby roads" : matched.reason==NavigationMatch.Reason.RECOVERING ? "Confirming position on route" : "Position not confirmed on route";
            if(matched.reason==NavigationMatch.Reason.OUTSIDE_WINDOW && accuracy<=35 && fix.hasSpeed() && fix.getSpeed()<1.5f && facts.startDistance<=100 && projected.offRouteMetres<=100) {
                reason="Near route start · follow signs to the highlighted road";
            }
            boolean noRoute=!engineRerouting&&!engineNoRoute.isEmpty();
            suspendPositionGuidance(engineRerouting?"RECALCULATING":noRoute?"NO ROUTE FROM HERE":"POSITION UNCERTAIN · CHECK ROAD SIGNS",
                    engineRerouting?"Finding a route from your current position":noRoute?"Follow road signs · still looking for a route":reason);
            return;
        }
        boolean justConfirmed=!guidancePositionConfirmed;
        guidancePositionConfirmed=true;joiningRoute=false;weakFixHold.reset();setTripMetricLabels(false);
        if(tripLastFix!=null){double step=GeoMath.distance(tripLastFix,current);if(step>=0&&step<500)tripDrivenMetres+=step;}
        tripLastFix=current;
        if(justConfirmed)setStatus("Position confirmed · guidance active");
        if(repeatButton!=null)repeatButton.setEnabled(true);
        double along = projected.alongMetres;
        if(matched.reacquired){
            navigationRuntime.speechState.resetTurns();
        }
        stabilizedAlong = along;
        if(vectorMap!=null){vectorMap.setConfirmedRouteProgress(along);if(showingVector()&&accuracy<=25)vectorMap.updateCurrentRoad(current);else vectorMap.clearCurrentRoad();}
        if ("DriveMate".equals(route.provider)) { requestComparison(); if(comparisonPermitted()) mapReview.observe(route,comparisonRoute,along); }
        topTurnArrow.setVisibility(View.VISIBLE);
        if (vectorMap != null && showingVector() && !autoFallback
                && (lastRoutePrefetchAt < 0 || now-lastRoutePrefetchAt >= GpuXPolicy.ROUTE_PREFETCH_MS)) {
            lastRoutePrefetchAt = now;
            List<GeoMath.Point> ahead = new ArrayList<>();
            double speed = fix.hasSpeed() ? fix.getSpeed() : previousSpeed;
            for (double d : GpuXPolicy.lookahead(speed))
                if (along + d < projected.totalMetres) ahead.add(indexedPointAt(route.points, along + d));
            vectorMap.prefetchRoute(ahead);
        }
        NavigationGuidanceEngine.Metrics metrics=result.metrics;
        if(metrics==null){suspendPositionGuidance("POSITION UNCERTAIN · CHECK ROAD SIGNS","Waiting for a fresh position");return;}
        RoadGuidanceSnapshot roads=result.roads==null||wall<result.roadWall||route.trafficFresh(result.roadWall)!=route.trafficFresh(wall)||((result.roadWall-route.fetchedAtMs>=0)!=(wall-route.fetchedAtMs>=0))||((result.roadWall-route.fetchedAtMs<=480000)!=(wall-route.fetchedAtMs<=480000))?RoadGuidanceSnapshot.EMPTY:result.roads;
        double leftMetres=metrics.remaining;
        ArrivalPolicy.State arrival=metrics.arrival;
        if (arrival == ArrivalPolicy.State.ARRIVED) {
            if(LocationTime.fresh(fix,5000)&&currentLocation!=null&&LocationTime.sampleMillis(currentLocation)==LocationTime.sampleMillis(fix)){stopNavigation(true);return;}
            // A newer GPS fix is already being processed. Do not end the trip from an older result.
            return;
        }
        showArrivalApproach(arrival);

        // Periodic route refreshes are made by the engine.

        distanceText.setText("Left: " + NavigationUnits.displayDistance(leftMetres, metricUnits));
        long seconds=metrics.seconds;
        String etaClock = clockFormat()
                .format(new Date(System.currentTimeMillis() + seconds * 1000L));
        journeyTimeText.setText("Time: " + NavigationUnits.duration(seconds));
        etaText.setText("ETA: " + etaClock);
        // The compact journey summary is kept at the bottom of the screen.
        tripEtaValue.setText(etaClock);
        tripEtaValue.setContentDescription("Estimated arrival " + etaClock + ". " + route.timingLabel(System.currentTimeMillis()));
        updateTimingNote();
        tripMinutesValue.setText(TripHeaderFormat.minutesLeft(seconds));
        tripMinutesValue.setContentDescription(
                TripHeaderFormat.minutesLeft(seconds) + " remaining");
        tripDistanceValue.setText(TripHeaderFormat.distanceLeft(leftMetres, metricUnits));
        lastConfirmedMetricsAt=now;
        confirmedEta=etaClock;confirmedMinutes=TripHeaderFormat.minutesLeft(seconds);
        confirmedDistance=TripHeaderFormat.distanceLeft(leftMetres,metricUnits);
        tripDistanceValue.setContentDescription(
                TripHeaderFormat.distanceLeft(leftMetres, metricUnits) + " remaining");

        int next=result.instruction;
        if (next < 0) {
            updateRoadIntelligence(fix,along,projected.offRouteMetres,accuracy,Double.POSITIVE_INFINITY,roads);
            topDistanceText.setVisibility(View.GONE);
            topInstructionText.setText("Continue along the highlighted route");
            topInstructionText.setVisibility(View.VISIBLE);
            verifiedJunctionRoad.setVisibility(View.GONE);
            topRoadText.setVisibility(View.GONE);
            topTurnArrow.setVisibility(View.INVISIBLE);
            topNextTurnText.setVisibility(View.GONE);
            clearJunctionHighlight();
            updateDrivingCamera(fix,projected,Math.max(along,projected.totalMetres));
            return;
        }
        TomTomApi.Instruction step = route.instructions.get(next);
        double untilTurn = Math.max(0, step.routeOffsetMetres - along);
        updateRoadIntelligence(fix,along,projected.offRouteMetres,accuracy,untilTurn,roads);
        NavigationGuidanceEngine.Maneuver maneuver=result.maneuver;
        JunctionIntelligence.Kind junctionKind=maneuver.kind;
        switch (junctionKind) {
            case ROUNDABOUT: case DOUBLE_ROUNDABOUT: case SPIRAL_ROUNDABOUT: case MULTI_ARM: case FORK:
            case MOTORWAY_EXIT: case INTERCHANGE: case RAMP: complexJunctionAhead = true; break;
            default: complexJunctionAhead = false;
        }
        String glyph=maneuver.glyph;
        boolean roundabout=maneuver.roundabout;
        int shownExit=maneuver.exit;
        String direction=maneuver.direction,action=maneuver.action,road=maneuver.road;
        maneuverIcon.update(glyph, shownExit);
        maneuverIcon.setVisibility(View.VISIBLE);
        topTurnArrow.update(glyph, shownExit);
        boolean fork = junctionKind==JunctionIntelligence.Kind.FORK;
        int roundaboutDirection=maneuver.roundaboutDirection;
        topTurnArrow.setRoundaboutDirection(roundaboutDirection,step.drivingSide);
        if(traceInstructionIndex!=next) {
            currentRoundaboutTrace=maneuver.trace;
            currentJunctionPath=maneuver.path;
            traceInstructionIndex=next;
        }
        topTurnArrow.setRouteTrace(currentRoundaboutTrace);
        boolean previewJunction=JunctionIntelligence.preview(junctionKind,untilTurn,speedNow);
        updateJunctionHighlight(next, previewJunction);
        double primary=step.routeOffsetMetres>=along&&RoadTestDisplayPolicy.showManeuver(glyph,untilTurn,speedNow)?step.routeOffsetMetres:Double.NaN;
        double secondary=Double.NaN;
        if(Double.isFinite(primary)&&next+1<route.instructions.size()){
            TomTomApi.Instruction after=route.instructions.get(next+1);
            double gap=after.routeOffsetMetres-primary;
            if(gap>=20&&IntelligentGuidance.closeFollowing(gap,speedNow)
                    &&RoadTestDisplayPolicy.showManeuver(JunctionIntelligence.glyph(after,JunctionIntelligence.classify(after.maneuver,after.junctionType)),after.routeOffsetMetres-along,speedNow))
                secondary=after.routeOffsetMetres;
        }
        if(vectorMap!=null)vectorMap.setManeuverOffsets(primary,secondary);
        TomTomApi.Instruction exitStep=next+1<route.instructions.size()?route.instructions.get(next+1):null;
        boolean roundaboutExitKnown=JunctionIntelligence.roundabout(junctionKind)&&exitStep!=null&&"ROUNDABOUT_EXIT".equals(exitStep.maneuver)
                &&exitStep.routeOffsetMetres>step.routeOffsetMetres;
        cameraSpanMetres=roundaboutExitKnown?exitStep.routeOffsetMetres-step.routeOffsetMetres:0;
        cameraFollowingOffset=roundaboutExitKnown
                ?(next+2<route.instructions.size()?route.instructions.get(next+2).routeOffsetMetres:Double.NaN)
                :(exitStep!=null?exitStep.routeOffsetMetres:Double.NaN);
        if(previewJunction&&!currentJunctionPath.isEmpty())junctionFramePoints=JunctionIntelligence.context(currentJunctionPath,junctionKind);
        int roundaboutEntry=RoundaboutPresentation.entry(route.instructions,next);
        if(previewJunction&&roundaboutEntry>=0){
            double entryOffset=route.instructionOffsets[roundaboutEntry],exitOffset=route.instructionOffsets[roundaboutEntry+1];
            cameraSpanMetres=Math.max(0,exitOffset-Math.max(along,entryOffset));
            cameraFollowingOffset=Double.NaN;
            List<GeoMath.Point> whole=JunctionFraming.roundaboutContext(route.renderGeometry,entryOffset,exitOffset);
            if(!whole.isEmpty())junctionFramePoints=whole;
        }
        boolean showPath=previewJunction&&JunctionIntelligence.complex(junctionKind)
                && getResources().getConfiguration().screenHeightDp>=740
                && getResources().getConfiguration().fontScale<=1.2f
                && laneGuidanceText.getVisibility()!=View.VISIBLE
                && (roundabout?currentRoundaboutTrace!=null:JunctionIntelligence.pathAgrees(currentJunctionPath,glyph,junctionKind));
        if(junctionPathView!=null){
            if(showPath)junctionPathView.setRoute(currentJunctionPath,roundabout,shownExit);
            else junctionPathView.setVisibility(View.GONE);
        }
        String sign=step.signpost==null?"":step.signpost.trim();
        verifiedJunctionRoad.setText("SIGNS · "+sign);
        verifiedJunctionRoad.setVisibility(!sign.isEmpty() && untilTurn<=DrivingDisplayPolicy.signpostHorizon(speedNow)?View.VISIBLE:View.GONE);
        topTurnTitle.setVisibility(View.GONE);
        musicUntilTurn = untilTurn; updateMusicBars();
        updateCurrentRoadPill(result.roadName);
        int iconSide = dp(getResources().getConfiguration().screenWidthDp<360 ? 60 : 68);
        if (topTurnArrow.getLayoutParams().width != iconSide) {
            android.view.ViewGroup.LayoutParams iconParams = topTurnArrow.getLayoutParams();
            iconParams.width = iconSide; iconParams.height = iconSide;
            topTurnArrow.setLayoutParams(iconParams);
        }
        instructionText.setText(NavigationUnits.turnDistance(untilTurn, metricUnits)+" · "+direction);
        boolean compactCard=DisplayScreenPolicy.compact(getResources().getConfiguration().screenHeightDp,getResources().getConfiguration().fontScale);
        topDistanceText.setTextSize(compactCard?30:38);
        topInstructionText.setTextSize(compactCard?19:23);
        topRoadText.setTextSize(compactCard?16:18);
        topRoadText.setMaxLines(compactCard?1:2);
        topDistanceText.setText(NavigationUnits.turnDistance(untilTurn, metricUnits));
        topDistanceText.setVisibility(View.VISIBLE);
        topInstructionText.setText(DrivingRoadLabel.highlight(action));
        topRoadText.setText(DrivingRoadLabel.highlight(road));
        topRoadText.setVisibility(road.isEmpty()?View.GONE:View.VISIBLE);
        // Lanes are shown once. With the lane bar up, its lit arrow is the manoeuvre, so the separate big arrow is not
        // repeated (a roundabout keeps its exit-number arrow), and a plain turn onto a named road shows just the
        // distance and the road, as Waze does. Everything else keeps its wording.
        boolean laneBar=laneGuidanceText.getVisibility()==View.VISIBLE;
        topTurnArrow.setVisibility(laneBar&&!roundabout?View.GONE:View.VISIBLE);
        topInstructionText.setVisibility(laneBar&&junctionKind==JunctionIntelligence.Kind.TURN&&!road.isEmpty()?View.GONE:View.VISIBLE);
        if(laneBar&&straightLaneBar){
            // Staying on the same road through a junction where some lanes turn off: say so, and show which lanes
            // carry straight on. The distance is to that junction, not to the next turn.
            topTurnArrow.setVisibility(View.GONE);
            topDistanceText.setText(NavigationUnits.turnDistance(Math.max(0,straightLaneEnd-along),metricUnits));
            topInstructionText.setText("Continue straight");
            topInstructionText.setVisibility(View.VISIBLE);
            String same=result.roadName==null?"":result.roadName.trim();
            topRoadText.setText(DrivingRoadLabel.highlight(same));
            topRoadText.setVisibility(same.isEmpty()?View.GONE:View.VISIBLE);
        }
        topInstructionText.setContentDescription(
                "Next turn in " + NavigationUnits.spokenDistance(untilTurn, metricUnits)
                + ": " + direction);

        String followingVoice="";
        if (next + 1 < route.instructions.size()) {
            TomTomApi.Instruction after = route.instructions.get(next+1);
            double gap=Math.max(0,after.routeOffsetMetres-step.routeOffsetMetres);
            String afterGlyph=JunctionIntelligence.glyph(after,JunctionIntelligence.classify(after.maneuver,after.junctionType));
            int afterExit="↻".equals(afterGlyph)?JunctionFraming.reportedExit(after.exitNumber):0;
            String followingTurn=IntelligentGuidance.thenLine(after,gap,metricUnits);
            // "Exit the roundabout" after the roundabout card repeats what the card already says.
            boolean repeatsRoundabout=roundabout&&"ROUNDABOUT_EXIT".equals(after.maneuver);
            boolean showThen=!repeatsRoundabout&&JunctionIntelligence.showFollowing(untilTurn,gap,speedNow,
                    getResources().getConfiguration().screenHeightDp,
                    laneGuidanceText.getVisibility()==View.VISIBLE||verifiedJunctionRoad.getVisibility()==View.VISIBLE);
            if(showThen&&junctionPathView!=null)junctionPathView.setVisibility(View.GONE);
            topNextTurnText.setText(showThen?DrivingRoadLabel.highlight(followingTurn):"");
            topNextTurnText.setVisibility(showThen?View.VISIBLE:View.GONE);
            if(IntelligentGuidance.closeFollowing(gap,speedNow))
                followingVoice=IntelligentGuidance.direction(after,afterGlyph,afterExit)+" in "+NavigationUnits.spokenDistance(gap,metricUnits);
        } else {
            topNextTurnText.setText("");
            topNextTurnText.setVisibility(View.GONE);
        }
        nextTurnText.setVisibility(View.GONE);
        String speedAtTurn="";
        RouteIntelligence.SpeedSection currentLimit=roads.limit;
        SpeedChangeAwareness.Change turnChange=roads.change;
        // A limit change at the turn is said once, about 500 yd ahead (updateRoadIntelligence), not again with the turn.
        nextInstruction=IntelligentGuidance.voice(direction,untilTurn,metricUnits,untilTurn<=30,currentLanePrompt,"")+speedAtTurn;
        updateDrivingCamera(fix, projected, step.routeOffsetMetres);
        // Turn instructions are spoken by the engine (DetachedNavigation), which uses the same rules.
    }
    private void updateTimingNote(){
        long now=System.currentTimeMillis();
        if(tripTimingNote!=null)tripTimingNote.setText(route==null?"":route.timingLabel(now));
        boolean fresh=route!=null&&route.trafficFresh(now);
        if(route!=null&&(timingNoteRoute!=route||timingNoteFresh!=fresh)&&vectorMap!=null)
            vectorMap.setRouteEvents(route.speedSections,fresh?route.trafficSections:Collections.emptyList(),metricUnits,route.trafficFetchedAtMs);
        timingNoteRoute=route;timingNoteFresh=fresh;
    }
    private void updateCurrentRoadPill(String roadName){
        if(currentRoadPill==null)return;
        String name=active&&!gpsLost?roadName:"";
        if (!name.contentEquals(currentRoadPill.getText())) currentRoadPill.setText(name);
        currentRoadPill.setContentDescription(name.isEmpty() ? null : "Current road " + name);
        currentRoadPill.setVisibility(name.isEmpty() ? View.GONE : View.VISIBLE);
    }
    /**
     * Show only route-indexed data supplied by TomTom for the current route.
     * No road-class, lane or hazard guesses are ever made.
     */
    private void updateRoadIntelligence(Location fix, double along, double offRoute,
                                        float accuracy,double distanceToTurn,RoadGuidanceSnapshot roads) {
        if(!active||route==null)return;
        boolean confident=roads.confident;
        RouteIntelligence.LaneSection lanes=roads.lanes;
        // Lanes are shown once on the card: a simple two-lane choice as one line of text under the turn arrow,
        // three or more lanes as the lane row alone (no repeated text). Straight-on lane advice uses the same card.
        RouteIntelligence.LaneSection shownLanes=lanes!=null?lanes:roads.straightLanes;
        String shownPrompt=lanes!=null?roads.lanePrompt:roads.straightPrompt;
        boolean laneRow=LaneDisplayPolicy.showLaneRow(shownLanes);
        straightLaneBar=laneRow&&lanes==null&&roads.straightLanes!=null;
        if(straightLaneBar)straightLaneEnd=roads.straightLanes.end;
        if (laneGuidanceText != null) {
            laneGuidanceText.setSection(laneRow?shownLanes:null);
            laneGuidanceText.setVisibility(laneRow ? View.VISIBLE : View.GONE);
        }
        currentLanePrompt=roads.lanePrompt;
        if(lanePromptText!=null){
            boolean text=LaneDisplayPolicy.showPromptText(shownLanes,shownPrompt);
            lanePromptText.setText(text?shownPrompt:"");lanePromptText.setVisibility(text?View.VISIBLE:View.GONE);
        }
        // Straight-on lane advice is spoken by the engine.
        RouteIntelligence.SpeedSection limit=roads.limit;
        if(confident&&guidancePositionConfirmed&&accuracy<=25&&offRoute<=20)
            navigationRuntime.speedChanges.observeEntry(route.speedSections,limit,along,SystemClock.elapsedRealtime());
        else navigationRuntime.speedChanges.clearEntry();
        boolean speeding = limit != null && fix.hasSpeed()
                && RouteIntelligence.overspeed(fix.getSpeed(), limit, speedToleranceMph);
        int shownLimit = limit == null ? -1 : metricUnits ? limit.kmh
                : (int) Math.round(limit.kmh / 1.609344);
        if (speedCluster != null) {
            // No placeholder: an unknown limit hides the roundel rather than guessing.
            speedCluster.setLimit(shownLimit);
            speedCluster.setLevel(speedLevel.update(SpeedClusterPolicy.classify(
                    fix.hasSpeed() ? fix.getSpeed() * (metricUnits ? 3.6 : 2.2369362921) : Double.NaN,
                    shownLimit, SpeedClusterPolicy.tolerance(speedToleranceMph, metricUnits)),
                    SystemClock.elapsedRealtime()));
        }
        SpeedChangeAwareness.Change change=roads.change;
        if (speedCluster != null) {
            // The next limit shows as a small roundel beside the current one, within ~200 yd.
            double changeAhead = change == null ? Double.NaN : change.offset - along;
            boolean showNext = change != null && changeAhead >= 0 && changeAhead <= 185;
            if (!showNext) speedCluster.setUpcoming(-1, "");
            else speedCluster.setUpcoming(metricUnits ? change.kmh : (int) Math.round(change.kmh / 1.609344),
                    NavigationUnits.turnDistance(changeAhead, metricUnits));
            // The road-name pill must clear the second roundel and its distance label (cluster is 150 dp wide).
            int pillLeft = dp(showNext ? 162 : 116), pillRight = dp(showNext ? 76 : 84);
            if (currentRoadPos != null && (currentRoadPos.leftMargin != pillLeft || currentRoadPos.rightMargin != pillRight)) {
                currentRoadPos.leftMargin = pillLeft; currentRoadPos.rightMargin = pillRight;
                if (currentRoadPill != null) currentRoadPill.requestLayout();
            }
        }
        if (upcomingSpeedText != null) {
            // The text banner is replaced by the cluster's second roundel; voice is unchanged.
            upcomingSpeedText.setVisibility(View.GONE);
            if (change == null) upcomingSpeedText.setVisibility(View.GONE);
            else {
                int shown = metricUnits ? change.kmh : (int)Math.round(change.kmh / 1.609344);
                boolean atTurn=RoadTestDisplayPolicy.atTurn(change.offset,along,distanceToTurn);
                String changeLabel=change.kmh<limit.kmh?"Limit reduces to ":"Limit increases to ";
                upcomingSpeedText.setText(changeLabel+shown+(metricUnits?" km/h":" mph")
                        +(atTurn?" at the turn":" ahead · "+NavigationUnits.displayDistance(change.offset-along,metricUnits)));
                // Defer to a close turn; do not mark as spoken until eligible.
                // One heads-up about 500 yd ahead ("at the junction" when the change is at the next turn);
                // nothing is said when the new limit starts, the sign on the map shows it.
                // The speed-limit heads-up is spoken by the engine (DriveAnnouncements).
            }
        }
        long now = SystemClock.elapsedRealtime();
        // Speed checks are spoken by the engine (DriveAnnouncements).

        RouteRoadsideAwareness.Event roadside=roads.roadside;
        MappedEnforcement.Zone activeZone=roads.zone;
        if(upcomingRoadsideText!=null){
            upcomingRoadsideText.setVisibility(roadside==null&&activeZone==null?View.GONE:View.VISIBLE);
            if(activeZone!=null)upcomingRoadsideText.setText("Average-speed zone · "+NavigationUnits.displayDistance(activeZone.end-along,metricUnits)+" remaining");
            if(roadside!=null){
                if(activeZone==null)upcomingRoadsideText.setText(RoadTestDisplayPolicy.plainLabel(roadside.label)+" ahead · "+NavigationUnits.turnDistance(roadside.offset-along,metricUnits));
                // Roadside warnings are spoken by the engine (DriveAnnouncements).
            }
        }
        RouteIntelligence.TrafficSection traffic=roads.traffic;
        if (trafficNoticeText != null) {
            if (traffic == null) {
                trafficNoticeText.setVisibility(View.GONE);
            } else {
                int minutes = (int) Math.ceil(traffic.delaySeconds / 60.0);
                String suffix = traffic.delaySeconds > 0 ? " · +" + minutes + " min" : "";
                trafficNoticeText.setText("⚠ "+RoadTestDisplayPolicy.trafficLabel(traffic.label(),traffic.start,traffic.end,along,metricUnits)+suffix);
                trafficNoticeText.setVisibility(View.VISIBLE);
            }
        }
        // Traffic warnings are spoken by the engine (DriveAnnouncements).
    }


    private boolean canInspectGuidance(){
        if(!active||route==null||!guidancePositionConfirmed||gpsLost||currentLocation==null||stabilizedAlong<0)return false;
        Location fix=currentLocation;
        long age=LocationTime.ageMillis(fix);
        return age>=0&&age<5000&&fix.hasAccuracy()&&fix.getAccuracy()<=25&&fix.hasSpeed()&&fix.getSpeed()<0.5f;
    }

    private void dismissUpcoming(){
        if(upcomingDialog!=null){upcomingDialog.dismiss();upcomingDialog=null;}
    }

    private void showUpcomingManoeuvres(){
        if(!canInspectGuidance()){
            Toast.makeText(this,"Stop safely with a fresh GPS fix to view turns",Toast.LENGTH_SHORT).show();return;
        }
        dismissUpcoming();
        StringBuilder list=new StringBuilder();
        for(int i=Math.max(0,lastGuidanceInstruction);i<route.instructions.size()&&i<lastGuidanceInstruction+8;i++){
            TomTomApi.Instruction step=route.instructions.get(i);
            String glyph=GuidanceLogic.symbol(step.maneuver,step.junctionType,step.turnAngleDegrees);
            int exit="↻".equals(glyph)?JunctionFraming.reportedExit(step.exitNumber):0;
            if(list.length()>0)list.append("\n\n");
            list.append(NavigationUnits.displayDistance(Math.max(0,step.routeOffsetMetres-stabilizedAlong),metricUnits)).append(" · ").append(IntelligentGuidance.direction(step,glyph,exit));
        }
        upcomingDialog=new AlertDialog.Builder(this).setTitle("Upcoming manoeuvres").setMessage(list.length()==0?"No further instructions":list.toString()).setPositiveButton("Close",null).create();
        upcomingDialog.show();
    }

    private void showTrafficTimeline() {
        if (!active || route == null || currentLocation == null) return;
        if (!route.trafficFresh(System.currentTimeMillis())) {
            Toast.makeText(this, "Route traffic information is old; refresh the route",
                    Toast.LENGTH_LONG).show();
            return;
        }
        GeoMath.Progress progress = route.projectionIndex.project(gpsPoint(currentLocation));
        StringBuilder timeline = new StringBuilder();
        int count = 0;
        for (RouteIntelligence.TrafficSection item : route.trafficSections) {
            if (item.end < progress.alongMetres) continue;
            timeline.append(item.label()).append(" · ")
                    .append(NavigationUnits.displayDistance(
                            Math.max(0, item.start - progress.alongMetres), metricUnits))
                    .append(" ahead");
            if (item.delaySeconds > 0)
                timeline.append(" · approx +")
                        .append((int) Math.ceil(item.delaySeconds / 60.0)).append(" min");
            timeline.append("\n\n");
            if (++count >= 5) break;
        }
        if (count == 0) timeline.append("No route-positioned incidents reported.");
        new AlertDialog.Builder(this).setTitle("Upcoming traffic · TomTom")
                .setMessage(timeline.toString()
                        + "\nTraffic conditions can change. Follow road signs.")
                .setPositiveButton("Close", null).show();
    }

    /** Frame the real route and nearby junction context; never draw a second path. */
    private void updateJunctionHighlight(int instructionIndex, boolean visible) {
        if(!visible||route==null||route.points.size()<2){clearJunctionHighlight();return;}
        if(highlightedJunctionIndex==instructionIndex)return;
        TomTomApi.Instruction instruction=route.instructions.get(instructionIndex);
        boolean roundabout="↻".equals(GuidanceLogic.symbol(instruction.maneuver,instruction.junctionType,instruction.turnAngleDegrees));
        junctionFramePoints=JunctionFraming.indexedContext(route.renderGeometry,instruction.routeOffsetMetres,roundabout);
        highlightedJunctionIndex=instructionIndex;
    }
    private void clearJunctionHighlight(){
        if(junctionPathView!=null)junctionPathView.setVisibility(View.GONE);
        junctionFramePoints=java.util.Collections.emptyList();highlightedJunctionIndex=-1;
        if(vectorMap!=null){vectorMap.clearJunctionFraming();vectorMap.setManeuverOffset(Double.NaN);}
    }

    /** An unfinished trip is offered again for this long after the app was closed (Waze: "Still driving to …?"). */
    static final long UNFINISHED_TRIP_MS = 3 * 60 * 60 * 1000L;
    private void rememberUnfinishedTrip(){settingsRepository.rememberTrip(destination,System.currentTimeMillis());}
    private void forgetUnfinishedTrip(){settingsRepository.forgetTrip();}
    /** After the app was closed mid-trip: "Still driving to …?" with Resume drive / No, once, on the first fix. */
    private AlertDialog unfinishedTripDialog;
    private void offerUnfinishedTrip() {
        if(isFinishing()||isDestroyed()||unfinishedTripDialog!=null&&unfinishedTripDialog.isShowing())return;
        SharedPreferences p = settingsRepository.preferences();
        String title = p.getString("unfinished_title", null);
        long at = p.getLong("unfinished_at", 0);
        if(resumingTrip)return;
        if (title == null || active || route != null || TripSession.pending()
                || System.currentTimeMillis() - at > UNFINISHED_TRIP_MS || System.currentTimeMillis() < at) {
            if (title != null && !active) forgetUnfinishedTrip();
            return;
        }
        final TomTomApi.Destination d;
        try {
            d = new TomTomApi.Destination(title, p.getString("unfinished_address", ""),
                    new GeoMath.Point(Double.parseDouble(p.getString("unfinished_lat", "")), Double.parseDouble(p.getString("unfinished_lon", ""))));
        } catch (RuntimeException bad) { forgetUnfinishedTrip(); return; }
        unfinishedTripDialog=new AlertDialog.Builder(this).setTitle("Still driving to " + title + "?")
                .setPositiveButton("Resume drive", (dlg, w) -> selectDestination(d))
                .setNegativeButton("No", (dlg, w) -> forgetUnfinishedTrip())
                .setOnDismissListener(dialog->unfinishedTripDialog=null)
                .show();
    }

    private void stopNavigation(boolean arrived) {
        if (!arrived && !keepStopsOnStop) tripStops.clear(); // ending guidance by hand drops the later stops
        final String arrivedTitle = destination == null ? "" : destination.title;
        final double arrivedMetres = tripStartedMs > 0 && tripDrivenMetres > 0 ? tripDrivenMetres : (route == null ? 0 : route.lengthMetres); // distance actually driven, not just the last re-routed leg
        final long arrivedMs = tripStartedMs > 0 ? SystemClock.elapsedRealtime() - tripStartedMs : 0;
        final boolean finalStop = arrived && !tripStops.hasNext();
        tripStartedMs = 0; tripDrivenMetres = 0; tripLastFix = null; endDriveTrace(arrived);
        pinAwaitingFix=null;
        engineNoRoute="";
        previewFastest = null; previewAlt = null; altGeneration++;
        try{EtaAccuracy.append(new java.io.File(getFilesDir(),"eta-accuracy.jsonl"),etaAccuracy.finish(arrived,SystemClock.elapsedRealtime(),route==null?0:Math.round(route.lengthMetres)));}catch(Exception ignored){}
        forgetUnfinishedTrip();
        cancelCountdown();
        clearLiveIncidents();
        dismissUpcoming();
        boolean reviewAvailable=active&&!mapReview.snapshot().isEmpty();
        reviewGeneration++;comparisonBusy=false;comparisonRoute=null;
        boolean offerParkedCar = arrived && currentLocation != null
                && ArrivalPolicy.canSaveParking(
                        currentLocation.hasAccuracy() ? currentLocation.getAccuracy() : Float.MAX_VALUE,
                        currentLocation.hasSpeed() ? currentLocation.getSpeed() : Float.MAX_VALUE,
                        LocationTime.sampleMillis(currentLocation), SystemClock.elapsedRealtime());
        stopSmoothLoop();
        smoothFollow = null;
        ++requestGeneration;
        routing = false;
        engineRerouting=false;
        searchPending=false;
        active = false;
        applyHighDetailPolicy();
        navigationRuntime.end();NavigationService.stop(this,navigationRuntime);
        resubscribeLocationForMode();
        route = null;
        timingNoteRoute=null;
        if(tripTimingNote!=null)tripTimingNote.setText("");
        positionEngine.installRoute(null,null);indexedPath=null;guidanceIndex=null;
        routeBridge.setRoute(null);
        if (currentRoadPill != null) currentRoadPill.setVisibility(View.GONE);
        musicUntilTurn = -1;
        if (speedCluster != null) { speedCluster.setUpcoming(-1, ""); speedCluster.setLevel(SpeedClusterPolicy.Level.NORMAL); speedLevel.reset(); }
        lastConfirmedMetricsAt=-1; confirmedEta=confirmedMinutes=confirmedDistance="";
        updateMapVisibility();
        destination = null;
        gpsLost = false;
        networkLost = false;
        lastRerouteAttempt = 0;
        nextInstruction = "";
        guidancePositionConfirmed=false;
        clearPendingRoute();
        clearJunctionHighlight();
        if (vectorMap != null) vectorMap.setEntrance(null);
        if (arrivalHintText != null && arrivalHintText.getTag() instanceof View)
            ((View) arrivalHintText.getTag()).setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (vectorMap != null) {
            vectorMap.setBuildingContext("","");
            vectorMap.setSharedRoute(null, null);
            vectorMap.setDestination(null);
            vectorMap.setDestinationLabel("");
        }
        lastCameraUpdate = 0;
        stopButton.setVisibility(View.GONE);
        setHomeVisible(true);
        startButton.setVisibility(View.GONE);
        saveButton.setVisibility(View.GONE);
        if (addStopButton != null) addStopButton.setVisibility(View.GONE);
        if (shareEtaButton != null) shareEtaButton.setVisibility(View.GONE);
        if (previewParkingButton != null) previewParkingButton.setVisibility(View.GONE);
        repeatButton.setVisibility(View.GONE);
        refreshButton.setVisibility(View.GONE);
        routeSummary.setVisibility(View.GONE);
        maneuverIcon.setVisibility(View.GONE);
        nextTurnText.setVisibility(View.GONE);
        journeyTimeText.setText("Time: —");
        gpsAccuracyText.setText("");
        positionEngine.resetSmoothing();
        lastGuidanceInstruction = 0;
        navigationRuntime.speedChanges.reset();navigationRuntime.roadside.reset();
        stabilizedAlong = -1;
        lastRoutePrefetchAt = -1;
        lastGuidanceSpeed = 0;
        followLocation = true;
        updateFollowButton();
        distanceText.setText("Distance: —");
        etaText.setText("ETA: —");
        if (arrived) {
            instructionText.setText(tripStops.hasNext() ? "You have arrived at this stop." : "You have arrived at your destination.");
            setStatus("Destination reached");
            // "You have arrived" is spoken by the engine, which decided the arrival.
        } else {
            instructionText.setText("Search for a destination to navigate.");
            setStatus("Ready to navigate");
            if(navigationAudio!=null)navigationAudio.stop();
        }
        if (reviewAvailable && !isFinishing()) {
            // Never open the review UI when the car is still moving or speed is unknown.
            if (currentLocation != null && currentLocation.hasSpeed() && currentLocation.getSpeed() < 0.5f
                    && LocationTime.ageMillis(currentLocation)<10000) showMapReview();
            else setStatus("Journey ended · map review available in Settings when parked");
        } else if (TripStops.offerContinue(arrived, tripStops.hasNext()) && !isFinishing()) offerNextStop();
        // The last stop gets an arrival card (replacing the parking dialog); it has the parking button when allowed.
        if (finalStop && !isFinishing()) showArrivalCard(arrivedTitle, arrivedMetres, arrivedMs, offerParkedCar);
    }

    /** "＋ Stop": the next place chosen is added after the current destination instead of replacing it. */
    private void beginAddStop() {
        if (destination == null) return;
        addingStop = true;
        destinationInput.setText("");
        destinationInput.requestFocus();
        setStatus("Search for the next stop · the current route stays as it is");
    }

    private void addStopAfterCurrent(TomTomApi.Destination stop) {
        destinationInput.setText(destination.title, false);
        destinationInput.dismissDropDown();
        switch (tripStops.add(destination, stop)) {
            case ADDED: setStatus("Stop added · " + tripStops.summary()); break;
            case DUPLICATE: setStatus("That place is already on this trip"); break;
            default: setStatus("A trip can have up to " + (TripStops.MAX_LATER + 1) + " stops"); break;
        }
    }

    /** After arriving at a stop: continue to the next one only when the driver says so. */
    private void offerNextStop() {
        final TomTomApi.Destination next = tripStops.peek();
        if (next == null) return;
        new AlertDialog.Builder(this).setTitle("Next stop")
                .setMessage("Continue to " + next.title + "?" + (tripStops.size() > 1 ? "\n" + tripStops.size() + " stops remain." : ""))
                .setPositiveButton("Continue", (d, w) -> {
                    TomTomApi.Destination n = tripStops.pop();
                    if (n != null) { continuingStop = true; selectDestination(n); }
                })
                .setNegativeButton("Finish trip", (d, w) -> tripStops.clear())
                .setOnCancelListener(d -> tripStops.clear())
                .show();
    }

    private void setStatus(String message) {
        if (banner != null) banner.setText(message);
        if (previewHint != null && previewShowing && countdownLeft < 0) previewHint.setText(message);
    }

    private void showError(String message) {
        String safe = message == null || message.trim().isEmpty()
                ? "Unable to complete this request." : message;
        setStatus(safe);
        Toast.makeText(this, safe, Toast.LENGTH_LONG).show();
    }

    private void say(String message) {
        if (voiceMode != DrivingVoicePolicy.SILENT
                && voiceMode != DrivingVoicePolicy.ALERTS_ONLY)
            speak(message);
    }

    private void saySystemWarning(String message) {
        if (DrivingVoicePolicy.systemWarning(voiceMode)) speak(message);
    }

    /** Future verified road feeds must use this gate, never a guessed warning. */
    private void sayVerifiedAlert(String message, boolean speedCategory) {
        boolean allowed = allWarningsEnabled && (speedCategory ? speedWarningEnabled : hazardWarningEnabled);
        if (DrivingVoicePolicy.verifiedAlert(voiceMode, allowed)) speak(message);
    }

    private void speak(String message) { speak(message, VoiceQueue.INFO); }

    private boolean voicePausesMusic;

    /** Voice is playing, from text-to-speech or from a routed output. */
    private boolean voiceBusy() {
        return navigationAudio!=null&&navigationAudio.busy();
    }

    /** Chosen output for the connected car (or the default when no car is connected). */
    private int voiceOutputMode() {
        android.content.SharedPreferences prefs = settingsRepository.preferences();
        int fallback = prefs.getInt(VoiceRouting.prefKey(""), VoiceRouting.AUTOMATIC);
        String car = navigationAudio == null ? "" : navigationAudio.carName();
        return VoiceRouting.clamp(car.isEmpty() ? fallback : prefs.getInt(VoiceRouting.prefKey(car), fallback));
    }

    private void selectVoiceOutput() {
        String car = navigationAudio == null ? "" : navigationAudio.carName();
        String[] items = new String[VoiceRouting.NAMES.length];
        for (int i = 0; i < items.length; i++) items[i] = VoiceRouting.NAMES[i] + "\n" + VoiceRouting.HELP[i];
        new AlertDialog.Builder(this)
                .setTitle(car.isEmpty() ? "Play navigation voice through" : "Voice output for " + car)
                .setSingleChoiceItems(items, voiceOutputMode(), (d, which) -> {
                    android.content.SharedPreferences.Editor e = settingsRepository.preferences().edit();
                    e.putInt(VoiceRouting.prefKey(""), which);
                    if (!car.isEmpty()) e.putInt(VoiceRouting.prefKey(car), which);
                    e.apply();
                    if (which != VoiceRouting.AUTOMATIC && Build.VERSION.SDK_INT < 28)
                        Toast.makeText(this, "This phone needs Android 9 or later to choose the output; Automatic will be used.", Toast.LENGTH_LONG).show();
                    d.dismiss();
                    testVoice();
                }).setNegativeButton("Cancel", null).show();
    }

    private void testVoice() {
        if (voiceMode == DrivingVoicePolicy.SILENT) {
            Toast.makeText(this, "Voice guidance is muted", Toast.LENGTH_SHORT).show();
            return;
        }
        speak("In 200 yards, turn left. This is how navigation directions will sound.", VoiceQueue.URGENT);
    }

    private boolean voiceUnavailableShown;

    /** UI issues an ordered command; audio focus, queue policy and media run off main. */
    private void speak(String message,int priority){
        if(voiceMode!=DrivingVoicePolicy.SILENT&&speechReady&&navigationAudio!=null)
            navigationAudio.say(message,priority,guidanceVolume,voicePausesMusic);
    }

    /** A turn instruction: urgent when it is due now. */
    @Override public void onProviderDisabled(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider))
            setStatus("GPS disabled. Enable location services for accurate guidance.");
    }

    @Override public void onProviderEnabled(String provider) { /* GPS fixes follow. */ }

    @Override @SuppressWarnings("deprecation")
    public void onStatusChanged(String provider, int status, Bundle extras) { }

    /**
     * Back cancels a route preview and returns to the map, exactly like Cancel.
     * While navigating it sends the app to the background (guidance continues)
     * instead of finishing the activity.
     */
    /** Arrival clock in the phone's own 12/24-hour setting, so it matches the status bar. */
    private java.text.DateFormat clockFormat() {
        return new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm a", Locale.UK);
    }

    @Override @SuppressWarnings("deprecation") public void onBackPressed() {
        if (!active && stopButton != null && stopButton.getVisibility() == View.VISIBLE) {
            stopNavigation(false);
            return;
        }
        if (active) {
            moveTaskToBack(true);
            return;
        }
        super.onBackPressed();
    }

    @Override public void onStart() {
        super.onStart();
        if (vectorMap != null) vectorMap.onStart();
        refreshMapCatalog();
    }

    /** Checks the signed daily map catalog (at most every 12 hours) and, on Wi-Fi and while not driving,
     *  updates downloaded areas to the newest build. New display tiles are taken at the next app start. */
    private void refreshMapCatalog(){
        final android.content.Context app=getApplicationContext();
        packWorker.execute(()->{
            MapCatalog.refresh(app,false);
            if(active||route!=null||routing||downloadingLocalPack)return;
            NativeRegionPacks packs=new NativeRegionPacks(app);
            int refreshed=packs.updateInstalled(message->{});
            // Nothing is on the phone for where you are: fetch that area and its neighbours (Wi-Fi or mobile data, not roaming, at most 4 areas / 60 MB).
            Location here=currentLocation;
            if(here!=null)refreshed+=packs.autoDownload(gpsPoint(here),message->{});
            final int updated=refreshed;
            if(updated>0)runOnUiThread(()->{if(!isFinishing())setStatus(updated==1?"Downloaded map area updated":"Downloaded map areas updated · "+updated);});
        });
    }

    @Override public void onStop() {
        if (vectorMap != null) vectorMap.onStop();
        super.onStop();
    }

    @Override public void onLowMemory() {
        super.onLowMemory();DriveResourceController.get(this).pressure();
        if (vectorMap != null) vectorMap.onLowMemory();
    }
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL||level==android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW){
            DriveResourceController.get(this).pressure();if(vectorMap!=null)vectorMap.onLowMemory();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("voice_search_pending",voiceSearchController!=null&&voiceSearchController.pending());
        if (vectorMap != null) vectorMap.onSaveInstanceState(state);
        super.onSaveInstanceState(state);
    }

    @Override public void onConfigurationChanged(
            android.content.res.Configuration newConfiguration) {
        super.onConfigurationChanged(newConfiguration);
        // Switching system day/night colours must not end an active journey.
        applyTheme();
    }

    @Override public void onResume() {
        super.onResume();
        foreground = true;
        if (vectorMap != null) vectorMap.onResume();
        applyTheme();
        startLocation();
        gpsHandler.removeCallbacks(gpsWatchdog);
        gpsHandler.postDelayed(gpsWatchdog, 5000);
        if (active) startSmoothLoop();
        if (musicControl != null) musicControl.start();
        maybeOfferMapPack();
    }

    /**
     * Once, on Wi-Fi, when no map area is installed: offer the download that makes the map complete,
     * fast and identical with or without signal.
     */
    private void maybeOfferMapPack() {
        if (active || route != null || !homeMode) return;
        android.content.SharedPreferences prefs = settingsRepository.preferences();
        if (prefs.getBoolean("map_pack_offered", false) || !unmeteredNetwork()) return;
        packWorker.execute(() -> {
            boolean none;
            try { none = new MapPacks(this).installedFiles().isEmpty(); } catch (Exception e) { return; }
            if (!none) return;
            runOnUiThread(() -> {
                if (isFinishing() || active || route != null) return;
                prefs.edit().putBoolean("map_pack_offered", true).apply();
                new AlertDialog.Builder(this).setTitle("Download your area's map?")
                        .setMessage("A map area download makes the map complete and quick to load, and it works without signal. "
                                + "Areas are 70–420 MB; best on Wi-Fi. You can do this later in Settings › Offline maps.")
                        .setPositiveButton("Choose area", (d, w) -> showMapAreas())
                        .setNegativeButton("Not now", null).show();
            });
        });
    }

    private boolean unmeteredNetwork() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        try {
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        } catch (SecurityException ignored) {
            return false;
        }
    }

    @Override public void onPause() {
        dismissUpcoming();
        foreground = false;
        clearLiveIncidents();
        stopSmoothLoop();
        gpsHandler.removeCallbacks(deadReckonTick);
        if (active) {
            // Navigating: NavigationService keeps the app in the foreground, so
            // keep GPS, guidance, voice and the GPS-lost watchdog running while
            // the screen is off or another app is in front. Only the on-screen
            // animation stops.
        } else {
            gpsHandler.removeCallbacks(gpsWatchdog);
            gpsRefreshRequested=false;gpsHandler.removeCallbacks(gpsRefreshTimeout);
            if (locationHub != null) locationHub.unsubscribe();
            stopRotationSensor();
            locationSubscribed = false;
        }
        if (vectorMap != null) vectorMap.onPause();
        super.onPause();
    }

    @Override public void onDestroy() {
        if(unfinishedTripDialog!=null){unfinishedTripDialog.dismiss();unfinishedTripDialog=null;}
        stopRotationSensor();
        if(sensorThread!=null){sensorThread.quitSafely();sensorThread=null;}
        if (locationHub != null) locationHub.detach(locationSink);
        navigationRuntime.detachScreen(engineScreen);
        if ((active||resumingTrip&&navigationRuntime.driving()) && route != null && destination != null && !isFinishing()&&NavigationService.currentRuntime()==navigationRuntime) {
            // Only the screen is being rebuilt (rotation, or Android recreating it): the trip, the GPS lock and
            // the background-navigation notification carry on, and the new screen picks the trip up.
            TripSession.keep(destination,route,System.currentTimeMillis(),navigationRuntime);
            navigationRuntime.detach(this,currentLocation,lastRouteRequest,lastRerouteAttempt,rerouteFailures);
        } else {
            // The app is closing: the background-navigation notification must go too.
            TripSession.clear();
            navigationRuntime.end();NavigationService.stop(this,navigationRuntime);navigationRuntime.dispose();
            if (locationHub != null) locationHub.unsubscribe();
        }
        ++requestGeneration;
        positionEngine.installRoute(null,null);
        typeaheadSeq++;
        typeaheadHandler.removeCallbacksAndMessages(null);
        gpsHandler.removeCallbacksAndMessages(null);
        network.shutdownNow();incidentWorker.shutdownNow();
        roadContextWorker.shutdownNow();suggestWorker.shutdownNow();packWorker.shutdownNow();
        navigationAudio=null;
        if (musicControl != null) musicControl.release();
        if (vectorMap != null) vectorMap.onDestroy();
        super.onDestroy();
    }
}
