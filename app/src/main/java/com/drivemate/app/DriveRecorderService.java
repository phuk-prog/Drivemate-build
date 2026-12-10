package com.drivemate.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * One-tap drive recording: the screen goes into a small MP4 and the sound the app itself sends to the speakers (the
 * voice prompts, never the microphone) into a matching WAV, both started together with the drive trace so all three
 * share one start. Everything stays on this phone until the driver shares it.
 * Sized to stay readable: 720 px wide at 1.5 Mbps is about 11 MB a minute; "small" is 480 px at 0.6 Mbps.
 */
public final class DriveRecorderService extends Service {
    static final String ACTION_START = "com.drivemate.app.DRIVE_RECORD_START";
    static final String ACTION_STOP = "com.drivemate.app.DRIVE_RECORD_STOP";
    static final String EXTRA_CODE = "code", EXTRA_DATA = "data", EXTRA_SMALL = "small";
    static final String SHARE_DIR = "drive-share";
    static final int CLEAR_SHORT_SIDE = 720, SMALL_SHORT_SIDE = 480, VOICE_RATE = 16000;
    private static final String CHANNEL = "drive_recording";
    private static final int NOTE_ID = 4107;
    private static final long MAX_BYTES = 400L * 1024 * 1024, MIN_FREE_BYTES = 450L * 1024 * 1024;
    private static volatile boolean recording;
    private static volatile long startedWallMs;
    private static volatile String lastName = "";

    private MediaProjection projection;
    private MediaRecorder recorder;
    private VirtualDisplay display;
    private AudioRecord voice;
    private Thread voiceThread;
    private volatile boolean voiceRunning;
    private boolean stopping;

    static boolean isRecording() { return recording; }

    static long startedWallMs() { return startedWallMs; }

    static String lastName() { return lastName; }

    static File shareDir(Context context) {
        File dir = new File(context.getFilesDir(), SHARE_DIR);
        dir.mkdirs();
        return dir;
    }

    /** Newest screen recording on this phone, or null. */
    static File latest(Context context) { return newest(shareDir(context), ".mp4"); }

    /** Newest app-voice recording on this phone, or null. */
    static File latestVoice(Context context) { return newest(shareDir(context), ".wav"); }

    private static File newest(File dir, String suffix) {
        File[] found = dir.listFiles((d, name) -> name.startsWith("drive-") && name.endsWith(suffix));
        if (found == null || found.length == 0) return null;
        Arrays.sort(found, Comparator.comparingLong(File::lastModified));
        return found[found.length - 1];
    }

    /** Scaled capture size, multiples of 16 so every phone's hardware encoder accepts it; never larger than the screen. */
    static int[] videoSize(int sourceWidth, int sourceHeight, int shortSide) {
        int shortest = Math.max(1, Math.min(sourceWidth, sourceHeight));
        double scale = Math.min(1.0, shortSide / (double) shortest);
        return new int[] {aligned(sourceWidth * scale), aligned(sourceHeight * scale)};
    }

    private static int aligned(double value) { return Math.max(16, ((int) value) & ~15); }

    static int bitRate(boolean small) { return small ? 600_000 : 1_500_000; }

    /** 44-byte header for 16-bit mono PCM at VOICE_RATE; rewritten with the real length when recording ends. */
    static byte[] wavHeader(long dataBytes) {
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt((int) (36 + dataBytes)).put("WAVE".getBytes(StandardCharsets.US_ASCII));
        b.put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(VOICE_RATE).putInt(VOICE_RATE * 2).putShort((short) 2).putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt((int) dataBytes);
        return b.array();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            finishRecording();
            return START_NOT_STICKY;
        }
        if (recording) return START_NOT_STICKY;
        // RECORD_AUDIO is also what Android requires to capture the app's own playback; no microphone is opened.
        boolean audioAllowed = Build.VERSION.SDK_INT >= 29
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        try {
            startInForeground(audioAllowed);
            begin(intent, audioAllowed);
        } catch (Exception e) {
            DriveTrace.note("RECORDING_FAILED", String.valueOf(e));
            finishRecording();
        }
        return START_NOT_STICKY;
    }

    @SuppressWarnings("deprecation")
    private void startInForeground(boolean audioAllowed) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Drive recording", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, DriveRecorderService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification note = new Notification.Builder(this, CHANNEL)
                .setContentTitle("DriveMate is recording your drive")
                .setContentText(audioAllowed ? "Screen and app voice (no microphone) · tap Stop to finish" : "Screen only · tap Stop to finish")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause, "Stop", stop).build())
                .build();
        if (Build.VERSION.SDK_INT >= 30) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    | (audioAllowed ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0);
            startForeground(NOTE_ID, note, type);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTE_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTE_ID, note);
        }
    }

    @SuppressWarnings("deprecation")
    private static Intent grantData(Intent intent) {
        return Build.VERSION.SDK_INT >= 33 ? intent.getParcelableExtra(EXTRA_DATA, Intent.class) : intent.getParcelableExtra(EXTRA_DATA);
    }

    @SuppressWarnings("deprecation")
    private MediaRecorder newRecorder() {
        return Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
    }

    /** Uid of the text-to-speech engine, which is the process that actually plays the prompts; -1 if unknown. */
    private int engineUid() {
        try {
            String pkg = android.provider.Settings.Secure.getString(getContentResolver(), "tts_default_synth");
            if (pkg == null || pkg.isEmpty()) return -1;
            return getPackageManager().getApplicationInfo(pkg, 0).uid;
        } catch (Exception e) {
            return -1;
        }
    }

    private void begin(Intent intent, boolean audioAllowed) throws Exception {
        File dir = shareDir(this);
        if (dir.getUsableSpace() < MIN_FREE_BYTES) throw new IllegalStateException("Not enough free storage to record (need about 450 MB)");
        File[] old = dir.listFiles((d, name) -> name.startsWith("drive-") && (name.endsWith(".mp4") || name.endsWith(".wav")));
        if (old != null) for (File f : old) f.delete();
        boolean small = intent.getBooleanExtra(EXTRA_SMALL, false);
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int[] size = videoSize(metrics.widthPixels, metrics.heightPixels, small ? SMALL_SHORT_SIDE : CLEAR_SHORT_SIDE);
        String stamp = "drive-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.UK).format(new Date());
        File out = new File(dir, stamp + ".mp4");

        MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = manager.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), grantData(intent));
        // Android 14 requires a callback before the capture starts; it also ends the recording if the user stops capture.
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { finishRecording(); }
        }, new Handler(Looper.getMainLooper()));

        recorder = newRecorder();
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        recorder.setOutputFile(out.getAbsolutePath());
        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        recorder.setVideoSize(size[0], size[1]);
        recorder.setVideoFrameRate(15);
        recorder.setVideoEncodingBitRate(bitRate(small));
        recorder.setMaxFileSize(MAX_BYTES);
        recorder.setOnInfoListener((mr, what, extra) -> {
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) finishRecording();
        });
        recorder.prepare();
        display = projection.createVirtualDisplay("DriveMateDrive", size[0], size[1], metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, recorder.getSurface(), null, null);
        recording = true; // from here the voice prompts are spoken with a capturable usage (see NavigationAudioController)
        boolean voiceOn = audioAllowed && startVoiceCapture(new File(dir, stamp + ".wav"));
        recorder.start();
        startedWallMs = System.currentTimeMillis();
        lastName = out.getName();
        // The trace row's own seconds are video time zero, so video time = trace seconds minus this row's seconds.
        DriveTrace.note("RECORDING_START", out.getName() + " | " + size[0] + "x" + size[1] + " | " + (bitRate(small) / 1000) + " kbps"
                + " | appVoice=" + voiceOn + " | elapsed=" + SystemClock.elapsedRealtime());
    }

    @android.annotation.TargetApi(29)
    private boolean startVoiceCapture(File wav) {
        try {
            int ownUid = Process.myUid(), engine = engineUid();
            AudioPlaybackCaptureConfiguration.Builder config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .addMatchingUid(ownUid);
            if (engine > 0 && engine != ownUid) config.addMatchingUid(engine);
            AudioFormat format = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(VOICE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
            int minimum = AudioRecord.getMinBufferSize(VOICE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord capture = new AudioRecord.Builder().setAudioPlaybackCaptureConfig(config.build())
                    .setAudioFormat(format).setBufferSizeInBytes(Math.max(minimum, VOICE_RATE * 2)).build();
            if (capture.getState() != AudioRecord.STATE_INITIALIZED) {
                capture.release();
                DriveTrace.note("VOICE_CAPTURE_FAILED", "AudioRecord did not initialise");
                return false;
            }
            RandomAccessFile file = new RandomAccessFile(wav, "rw");
            file.setLength(0);
            file.write(wavHeader(0));
            voice = capture;
            voiceRunning = true;
            capture.startRecording();
            voiceThread = new Thread(() -> pump(capture, file), "DriveMateVoiceCapture");
            voiceThread.start();
            DriveTrace.note("VOICE_CAPTURE", "app uid=" + ownUid + " | tts engine uid=" + engine);
            return true;
        } catch (Exception e) {
            DriveTrace.note("VOICE_CAPTURE_FAILED", String.valueOf(e));
            return false;
        }
    }

    private void pump(AudioRecord capture, RandomAccessFile file) {
        byte[] buffer = new byte[VOICE_RATE / 5 * 2];
        long total = 0;
        try {
            while (voiceRunning) {
                int n = capture.read(buffer, 0, buffer.length);
                if (n > 0) { file.write(buffer, 0, n); total += n; }
                else if (n < 0) break;
            }
        } catch (Exception e) {
            DriveTrace.note("VOICE_CAPTURE_STOPPED", String.valueOf(e));
        } finally {
            try { file.seek(0); file.write(wavHeader(total)); file.close(); } catch (Exception ignored) { }
        }
    }

    private void stopVoiceCapture() {
        voiceRunning = false;
        AudioRecord capture = voice;
        voice = null;
        if (capture != null) {
            try { capture.stop(); } catch (RuntimeException ignored) { }
        }
        Thread thread = voiceThread;
        voiceThread = null;
        if (thread != null) {
            try { thread.join(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
        if (capture != null) {
            try { capture.release(); } catch (RuntimeException ignored) { }
        }
    }

    private void finishRecording() {
        if (stopping) return;
        stopping = true;
        boolean was = recording;
        recording = false;
        stopVoiceCapture();
        if (recorder != null) {
            try { recorder.stop(); } catch (RuntimeException e) { DriveTrace.note("RECORDING_EMPTY", String.valueOf(e)); }
            try { recorder.release(); } catch (RuntimeException ignored) { }
            recorder = null;
        }
        if (display != null) { display.release(); display = null; }
        if (projection != null) {
            MediaProjection p = projection;
            projection = null;
            try { p.stop(); } catch (RuntimeException ignored) { }
        }
        if (was) DriveTrace.note("RECORDING_END", lastName);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        finishRecording();
        super.onDestroy();
    }
}
