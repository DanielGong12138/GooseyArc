// SPDX-License-Identifier: GPL-3.0-only
package org.gooseyarc.relink;

import android.app.Activity;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;

public final class Probe extends Activity {
    private static final String TAG = "GAReLink";
    private static native short[] render(boolean nds, int fd, long bytes, int[] stats);
    private volatile boolean stopped;
    private Thread worker;
    private synchronized void record(String line) {
        try (FileOutputStream out = openFileOutput("result", MODE_APPEND)) {
            out.write((line + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
        Log.i(TAG, line);
    }
    private TextView label;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        label = new TextView(this);
        label.setText("GooseyArc · Audio relink test");
        setContentView(label);
        final String id = getIntent().getStringExtra("token");
        if (id == null || !id.matches("[0-9a-f]{16}")) return;
        worker = new Thread(() -> {
            try {
                System.loadLibrary("relink");
                test(id, false);
                test(id, true);
                record(id + " PASS");
                runOnUiThread(() -> label.setText("GooseyArc · PASS"));
            } catch (Throwable ex) {
                record(id + " FAIL " + ex);
                runOnUiThread(() -> label.setText("GooseyArc · FAIL"));
            }
        });
        worker.start();
    }

    @Override public void onStop() {
        stopped = true;
        if (worker != null) worker.interrupt();
        super.onStop();
    }

    private void test(String id, boolean nds) throws Exception {
        if (stopped) throw new InterruptedException();
        String name = nds ? "melonds" : "mgba";
        File f = new File(getCacheDir(), name);
        try (InputStream in = getAssets().open(name); FileOutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        int[] stats = new int[2];
        short[] pcm;
        try (ParcelFileDescriptor file = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)) {
            pcm = render(nds, file.getFd(), f.length(), stats);
        }
        if (pcm == null || stopped) throw new IllegalStateException(name + " render");
        int peak = 0, changes = 0, nonzero = 0;
        for (int i = 0; i < pcm.length; i += 2) {
            peak = Math.max(peak, Math.abs((int)pcm[i]));
            if (pcm[i] != 0) ++nonzero;
            if (i >= 2 && pcm[i] != pcm[i-2]) ++changes;
        }
        if (peak < 64 || nonzero < 4800 || changes < 100) throw new IllegalStateException(name + " silence");
        ByteBuffer bytes = ByteBuffer.allocate(pcm.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        bytes.asShortBuffer().put(pcm);
        StringBuilder sha = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes.array())) {
            sha.append(Integer.toHexString(256 + (b & 255)).substring(1));
        }
        AudioTrack track = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(bytes.capacity()).build();
        try {
            if (track.write(pcm, 0, pcm.length) != pcm.length || track.setVolume(0.12f) != AudioTrack.SUCCESS)
                throw new IllegalStateException("AudioTrack write");
            track.play();
            long limit = SystemClock.elapsedRealtime() + 5000;
            int head;
            while ((head = track.getPlaybackHeadPosition()) < pcm.length / 2) {
                if (stopped || SystemClock.elapsedRealtime() >= limit) throw new IllegalStateException("head " + head);
                Thread.sleep(20);
            }
            record(id + " " + name + " frames=" + stats[0] + " calls=" + stats[1] + " pcm=" + pcm.length / 2
                + " head=" + head + " peak=" + peak + " nonzero=" + nonzero + " changes=" + changes + " sha256=" + sha);
        } finally {
            track.release();
        }
    }
}
